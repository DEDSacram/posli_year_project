package cz.bazar.service;

import cz.bazar.config.ReservationProperties;
import cz.bazar.domain.*;
import cz.bazar.dto.Dtos.*;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.*;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.RateLimitProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.*;

/**
 * Rezervace inzerátu odděleně od transakcí. „Koupit nyní“ založí pending
 * rezervaci, prodejce ji potvrdí (pending → confirmed), a teprve dokončením
 * potvrzené rezervace vznikne {@link SaleTransaction} ve stavu completed.
 */
@Service
@RequiredArgsConstructor
public class ReservationService {
  public static final List<String> ACTIVE = List.of(Reservation.PENDING, Reservation.CONFIRMED);

  private final ReservationRepository reservations;
  private final ListingRepository listings;
  private final SaleTransactionRepository transactions;
  private final UserRepository users;
  private final ConversationRepository conversations;
  private final ChatMessageRepository messages;
  private final CurrentUserService current;
  private final ApiRateLimiter rateLimiter;
  private final RateLimitProperties limits;
  private final ReservationProperties props;
  private final AuditService audit;
  private final Dac7ArchiveService dac7Archive;
  private final RealtimeService realtime;

  /** Výsledek přiřazení rezervace prodejcem: nová/aktualizovaná rezervace + zrušené cizí. */
  public record AssignmentResult(Reservation reservation, List<Reservation> cancelled) {}

  /** Rezervace + příznak, zda vznikla nově (klient podle toho posílá úvodní zprávu). */
  public record ReserveResult(Reservation reservation, boolean created) {}

  /**
   * „Koupit nyní“: založí pending rezervaci čekající na potvrzení prodejcem.
   * Víc pending rezervací od různých kupců je povoleno; blokuje až confirmed.
   */
  @Transactional
  public ReserveResult reserve(Long listingId) {
    User buyer = current.require();
    rateLimiter.check("tx:" + buyer.getId(), limits.getReservation(),
        "Příliš mnoho rezervací. Zkuste to později.");
    // Řádkový zámek inzerátu serializuje souběžné rezervace i potvrzení.
    Listing l = listings.findByIdForUpdate(listingId)
        .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!"active".equals(l.getStatus())) throw ApiException.badRequest("LISTING_NOT_ACTIVE", "Inzerát není aktivní.");
    if (l.getSellerId().equals(buyer.getId())) throw ApiException.badRequest("OWN_LISTING", "Vlastní inzerát nelze rezervovat.");
    // Idempotence: stejný kupec + inzerát → vrátit existující aktivní rezervaci.
    var existing = reservations.findFirstByListingIdAndBuyerIdAndStatusInOrderByIdDesc(
        listingId, buyer.getId(), ACTIVE);
    if (existing.isPresent()) return new ReserveResult(existing.get(), false);
    if (reservations.existsByListingIdAndStatus(listingId, Reservation.CONFIRMED)) {
      throw ApiException.conflict("LISTING_RESERVED", "Inzerát má už potvrzenou rezervaci.");
    }
    OffsetDateTime now = OffsetDateTime.now();
    Reservation r = new Reservation();
    r.setListingId(listingId);
    r.setBuyerId(buyer.getId());
    r.setSellerId(l.getSellerId());
    r.setPriceCzk(l.getPriceCzk());
    r.setStatus(Reservation.PENDING);
    r.setSellerTypeSnapshot(l.getSellerTypeSnapshot());
    r.setCreatedAt(now);
    r.setExpiresAt(now.plus(props.getPendingTtl()));
    return new ReserveResult(reservations.save(r), true);
  }

  /**
   * Prodejce přiřadí rezervaci konkrétnímu kupci (z chatu — přijetí nabídky
   * nebo ruční rezervace). Rezervace tohoto kupce se potvrdí (nebo založí nová
   * confirmed), ostatní aktivní rezervace k inzerátu se zruší. Inzerát zůstává
   * aktivní, jen se zobrazí jako rezervovaný.
   */
  @Transactional
  public AssignmentResult reserveForBuyer(Listing listing, Long buyerId, BigDecimal price, Long actorId) {
    if (!"active".equals(listing.getStatus()))
      throw ApiException.conflict("LISTING_NOT_ACTIVE", "Inzerát není aktivní.");
    if (listing.getSellerId().equals(buyerId))
      throw ApiException.badRequest("OWN_LISTING", "Vlastní inzerát nelze rezervovat.");
    BigDecimal snapshot = PriceRules.normalize(price == null ? listing.getPriceCzk() : price);
    OffsetDateTime now = OffsetDateTime.now();
    List<Reservation> cancelled = new ArrayList<>();
    Reservation existingSame = null;
    for (Reservation other : reservations.findByListingIdAndStatusIn(listing.getId(), ACTIVE)) {
      if (other.getBuyerId().equals(buyerId)) {
        existingSame = other;
      } else {
        other.setStatus(Reservation.CANCELLED);
        other.setClosedAt(now);
        reservations.save(other);
        cancelled.add(other);
      }
    }
    Reservation r;
    if (existingSame != null) {
      existingSame.setPriceCzk(snapshot);
      existingSame.setStatus(Reservation.CONFIRMED);
      if (existingSame.getConfirmedAt() == null) existingSame.setConfirmedAt(now);
      existingSame.setExpiresAt(now.plus(props.getConfirmedTtl()));
      existingSame.setClosedAt(null);
      r = reservations.save(existingSame);
    } else {
      r = new Reservation();
      r.setListingId(listing.getId());
      r.setBuyerId(buyerId);
      r.setSellerId(listing.getSellerId());
      r.setPriceCzk(snapshot);
      r.setStatus(Reservation.CONFIRMED);
      r.setSellerTypeSnapshot(listing.getSellerTypeSnapshot());
      r.setCreatedAt(now);
      r.setConfirmedAt(now);
      r.setExpiresAt(now.plus(props.getConfirmedTtl()));
      r = reservations.save(r);
    }
    audit.log(actorId, "RESERVATION_ASSIGNED", "reservation", r.getId());
    return new AssignmentResult(r, cancelled);
  }

  /** Prodejce přímo potvrdí pending rezervaci (bez vazby na chat). */
  @Transactional
  public Reservation confirm(Long id) {
    User me = current.require();
    Reservation r = require(id);
    if (!r.getSellerId().equals(me.getId()))
      throw ApiException.forbidden("ONLY_SELLER", "Rezervaci může potvrdit jen prodejce.");
    if (!Reservation.PENDING.equals(r.getStatus()))
      throw ApiException.badRequest("INVALID_STATUS", "Potvrdit lze jen čekající rezervaci.");
    Listing listing = listings.findByIdForUpdate(r.getListingId())
        .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!"active".equals(listing.getStatus()))
      throw ApiException.conflict("LISTING_NOT_ACTIVE", "Inzerát už není aktivní.");
    OffsetDateTime now = OffsetDateTime.now();
    for (Reservation other : reservations.findByListingIdAndStatusIn(r.getListingId(), ACTIVE)) {
      if (!other.getId().equals(r.getId())) {
        other.setStatus(Reservation.CANCELLED);
        other.setClosedAt(now);
        reservations.save(other);
      }
    }
    r.setStatus(Reservation.CONFIRMED);
    r.setConfirmedAt(now);
    r.setExpiresAt(now.plus(props.getConfirmedTtl()));
    Reservation saved = reservations.save(r);
    audit.log(me.getId(), "RESERVATION_CONFIRMED", "reservation", r.getId());
    appendSystemMessage(r, me.getId(), "Rezervace byla potvrzena prodejcem.");
    return saved;
  }

  /** Zrušení pending/confirmed rezervace účastníkem. */
  @Transactional
  public Reservation cancel(Long id) {
    User me = current.require();
    Reservation r = require(id);
    requireParticipant(r, me);
    if (!ACTIVE.contains(r.getStatus()))
      throw ApiException.badRequest("INVALID_STATUS", "Zrušit lze jen aktivní rezervaci.");
    r.setStatus(Reservation.CANCELLED);
    r.setClosedAt(OffsetDateTime.now());
    Reservation saved = reservations.save(r);
    audit.log(me.getId(), "RESERVATION_CANCELLED", "reservation", id);
    appendSystemMessage(r, me.getId(), "Rezervace byla zrušena.");
    return saved;
  }

  /**
   * Dokončení potvrzené rezervace: atomicky vznikne completed transakce,
   * inzerát přejde do completed a ostatní aktivní rezervace se zruší.
   */
  @Transactional
  public SaleTransaction complete(Long id) {
    User me = current.require();
    Reservation r = require(id);
    requireParticipant(r, me);
    if (!Reservation.CONFIRMED.equals(r.getStatus()))
      throw ApiException.badRequest("INVALID_STATUS", "Dokončit lze jen potvrzenou rezervaci.");
    Listing listing = listings.findByIdForUpdate(r.getListingId())
        .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!"active".equals(listing.getStatus()))
      throw ApiException.conflict("LISTING_NOT_ACTIVE", "Inzerát už byl prodán nebo jinak ukončen.");
    OffsetDateTime now = OffsetDateTime.now();
    SaleTransaction t = new SaleTransaction();
    t.setListingId(r.getListingId());
    t.setBuyerId(r.getBuyerId());
    t.setSellerId(r.getSellerId());
    t.setPriceCzk(r.getPriceCzk());
    t.setStatus("completed");
    t.setSellerTypeSnapshot(r.getSellerTypeSnapshot());
    t.setCompletedAt(now);
    t.setConfirmedAt(r.getConfirmedAt() == null ? now : r.getConfirmedAt());
    SaleTransaction saved = transactions.save(t);
    dac7Archive.archiveSale(saved, listing);

    r.setStatus(Reservation.COMPLETED);
    r.setClosedAt(now);
    reservations.save(r);
    for (Reservation other : reservations.findByListingIdAndStatusIn(r.getListingId(), ACTIVE)) {
      if (!other.getId().equals(r.getId())) {
        other.setStatus(Reservation.CANCELLED);
        other.setClosedAt(now);
        reservations.save(other);
      }
    }
    listing.setStatus("completed");
    listings.save(listing);

    audit.log(me.getId(), "TRANSACTION_COMPLETED", "transaction", saved.getId());
    String buyerName = users.findById(r.getBuyerId()).map(User::getDisplayName).orElse(null);
    appendSystemMessage(r, me.getId(),
        "Dokončeno — prodáno za " + PriceRules.display(r.getPriceCzk())
            + " kupujícímu" + (buyerName == null ? "" : " " + buyerName) + ".");
    return saved;
  }

  /** Expirace pending/confirmed rezervací po TTL (volá scheduler i testy). */
  @Transactional
  public int expireOverdue(OffsetDateTime now) {
    List<Reservation> overdue = reservations.findByStatusInAndExpiresAtBefore(ACTIVE, now);
    for (Reservation r : overdue) {
      r.setStatus(Reservation.EXPIRED);
      r.setClosedAt(now);
      reservations.save(r);
    }
    return overdue.size();
  }

  @Transactional(readOnly = true)
  public List<Map<String, Object>> mine(String role) {
    User me = current.require();
    String r = role == null ? "all" : role.toLowerCase();
    if (!Set.of("all", "buyer", "seller").contains(r))
      throw ApiException.badRequest("INVALID_ROLE", "Role musí být buyer, seller nebo all.");
    List<Reservation> all = switch (r) {
      case "buyer" -> reservations.findByBuyerIdAndStatusInOrderByIdDesc(me.getId(), ACTIVE);
      case "seller" -> reservations.findBySellerIdAndStatusInOrderByIdDesc(me.getId(), ACTIVE);
      default -> reservations.findActiveForUser(me.getId(), ACTIVE);
    };
    Map<Long, String> titles = new HashMap<>();
    listings.findAllById(all.stream().map(Reservation::getListingId).distinct().toList())
        .forEach(l -> titles.put(l.getId(), l.getTitle()));
    return all.stream().map(res -> toMapInternal(res, titles.get(res.getListingId()))).toList();
  }

  public Map<String, Object> toMap(Reservation res) {
    return toMapInternal(res, listings.findById(res.getListingId()).map(Listing::getTitle).orElse(null));
  }

  public Map<String, Object> toMapInternal(Reservation res, String listingTitle) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", res.getId());
    m.put("listingId", res.getListingId());
    m.put("listingTitle", listingTitle);
    m.put("buyerId", res.getBuyerId());
    m.put("sellerId", res.getSellerId());
    m.put("priceCzk", res.getPriceCzk() == null ? null : res.getPriceCzk().setScale(PriceRules.SCALE));
    m.put("status", res.getStatus());
    m.put("sellerType", res.getSellerTypeSnapshot());
    m.put("createdAt", res.getCreatedAt());
    m.put("confirmed", res.getConfirmedAt() != null);
    m.put("confirmedAt", res.getConfirmedAt());
    m.put("expiresAt", res.getExpiresAt());
    m.put("closedAt", res.getClosedAt());
    m.put("role", roleOf(res));
    return m;
  }

  /** Kompaktní souhrn rezervace pro chat (stejný tvar polí jako dřív activeReservation). */
  public Map<String, Object> summary(Reservation res) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", res.getId());
    m.put("listingId", res.getListingId());
    m.put("buyerId", res.getBuyerId());
    m.put("sellerId", res.getSellerId());
    m.put("priceCzk", res.getPriceCzk() == null ? null : res.getPriceCzk().setScale(PriceRules.SCALE));
    m.put("status", res.getStatus());
    m.put("createdAt", res.getCreatedAt());
    m.put("confirmed", res.getConfirmedAt() != null);
    m.put("confirmedAt", res.getConfirmedAt());
    m.put("expiresAt", res.getExpiresAt());
    return m;
  }

  private void appendSystemMessage(Reservation r, Long senderId, String body) {
    Conversation c = conversations
        .findByBuyerIdAndSellerIdAndListingId(r.getBuyerId(), r.getSellerId(), r.getListingId())
        .orElse(null);
    if (c == null || c.getHiddenAt() != null) return;
    ChatMessage m = new ChatMessage();
    m.setConversationId(c.getId());
    m.setSenderId(senderId);
    m.setBodyText(body);
    m.setSentAt(OffsetDateTime.now());
    m.setKind(ChatMessage.KIND_SYSTEM);
    ChatMessage saved = messages.save(m);
    List<Long> participants = List.of(c.getBuyerId(), c.getSellerId());
    realtime.sendToUsersAfterCommit(participants, "chat_message",
        Map.of("message", ChatService.messageToMap(saved)));
    realtime.sendToUsersAfterCommit(participants, "conversation_changed",
        Map.of("conversationId", c.getId()));
  }

  private Reservation require(Long id) {
    return reservations.findById(id)
        .orElseThrow(() -> ApiException.notFound("RESERVATION_NOT_FOUND", "Rezervace nenalezena."));
  }

  private void requireParticipant(Reservation r, User me) {
    if (!r.getBuyerId().equals(me.getId()) && !r.getSellerId().equals(me.getId()))
      throw ApiException.forbidden("NOT_PARTICIPANT", "Nejste účastníkem rezervace.");
  }

  private String roleOf(Reservation r) {
    Long me = current.currentUserId();
    if (me == null) return null;
    if (me.equals(r.getBuyerId())) return "buyer";
    if (me.equals(r.getSellerId())) return "seller";
    return null;
  }
}
