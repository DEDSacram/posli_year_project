package cz.bazar.service;

import cz.bazar.domain.ChatMessage;
import cz.bazar.domain.Conversation;
import cz.bazar.domain.Listing;
import cz.bazar.domain.Review;
import cz.bazar.domain.SaleTransaction;
import cz.bazar.domain.User;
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
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class TransactionService {
  /** Právo spotřebitele na odstoupení od smlouvy: 14 dní od uzavření (§ 1829 OZ). */
  public static final int WITHDRAWAL_DAYS = 14;

  private final SaleTransactionRepository transactions;
  private final ListingRepository listings;
  private final ReviewRepository reviewRepo;
  private final UserRepository users;
  private final ConversationRepository conversations;
  private final ChatMessageRepository messages;
  private final CurrentUserService current;
  private final ApiRateLimiter rateLimiter;
  private final RateLimitProperties limits;
  private final AuditService audit;
  private final RealtimeService realtime;

  /** Výsledek přiřazení rezervace prodejcem: nová/aktualizovaná rezervace + zrušené cizí. */
  public record AssignmentResult(SaleTransaction transaction, List<SaleTransaction> cancelled) {}

  /** Rezervace + příznak, zda vznikla nově (klient podle toho posílá úvodní zprávu). */
  public record ReserveResult(SaleTransaction transaction, boolean created) {}

  @Transactional
  public ReserveResult reserve(Long listingId) {
    User buyer = current.require();
    rateLimiter.check("tx:" + buyer.getId(), limits.getReservation(),
        "Příliš mnoho rezervací. Zkuste to později.");
    // Řádkový zámek inzerátu serializuje souběžné rezervace různých kupců.
    Listing l = listings.findByIdForUpdate(listingId)
        .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!"active".equals(l.getStatus())) throw ApiException.badRequest("LISTING_NOT_ACTIVE", "Inzerát není aktivní.");
    if (l.getSellerId().equals(buyer.getId())) throw ApiException.badRequest("OWN_LISTING", "Vlastní inzerát nelze rezervovat.");
    // Idempotence: stejný kupec + inzerát → vrátit existující rezervaci místo duplikátu.
    var existing = transactions.findFirstByListingIdAndBuyerIdAndStatusOrderByIdDesc(listingId, buyer.getId(), "reserved");
    if (existing.isPresent()) return new ReserveResult(existing.get(), false);
    // Jeden inzerát smí mít nejvýše jednu aktivní rezervaci — jinak by šel
    // prodat dvakrát (dvě dokončení, dvě DAC7 evidence na jednu věc).
    if (transactions.existsByListingIdAndStatusAndBuyerIdNot(listingId, "reserved", buyer.getId())) {
      throw ApiException.conflict("LISTING_RESERVED", "Inzerát má už aktivní rezervaci.");
    }
    SaleTransaction t = new SaleTransaction();
    t.setListingId(listingId);
    t.setBuyerId(buyer.getId());
    t.setSellerId(l.getSellerId());
    t.setPriceCzk(l.getPriceCzk()); // snapshot ceny, ne priznani prodejce
    t.setStatus("reserved");
    t.setSellerTypeSnapshot(l.getSellerTypeSnapshot());
    t.setConfirmedAt(null); // buyer-initiated reservation awaits seller confirmation
    return new ReserveResult(transactions.save(t), true);
  }

  /**
   * Prodejce přiřadí rezervaci konkrétnímu kupci (z chatu — přijetí nabídky
   * nebo ruční rezervace vybranému zájemci). Inzerát smí mít jen jednu aktivní
   * rezervaci, proto se případná rezervace jiného kupce zruší. Inzerát zůstává
   * aktivní (z nabídky nemizí), jen se zobrazí jako rezervovaný.
   */
  @Transactional
  public AssignmentResult reserveForBuyer(Listing listing, Long buyerId, BigDecimal price, Long actorId) {
    if (!"active".equals(listing.getStatus()))
      throw ApiException.conflict("LISTING_NOT_ACTIVE", "Inzerát není aktivní.");
    if (listing.getSellerId().equals(buyerId))
      throw ApiException.badRequest("OWN_LISTING", "Vlastní inzerát nelze rezervovat.");
    BigDecimal snapshot = PriceRules.normalize(price == null ? listing.getPriceCzk() : price);
    List<SaleTransaction> cancelled = new ArrayList<>();
    SaleTransaction existingSame = null;
    for (SaleTransaction other : transactions.findByListingIdAndStatus(listing.getId(), "reserved")) {
      if (other.getBuyerId().equals(buyerId)) {
        existingSame = other;
      } else {
        other.setStatus("cancelled");
        transactions.save(other);
        cancelled.add(other);
      }
    }
    SaleTransaction t;
    OffsetDateTime now = OffsetDateTime.now();
    if (existingSame != null) {
      existingSame.setPriceCzk(snapshot);
      if (existingSame.getConfirmedAt() == null) existingSame.setConfirmedAt(now);
      t = transactions.save(existingSame);
    } else {
      t = new SaleTransaction();
      t.setListingId(listing.getId());
      t.setBuyerId(buyerId);
      t.setSellerId(listing.getSellerId());
      t.setPriceCzk(snapshot);
      t.setStatus("reserved");
      t.setSellerTypeSnapshot(listing.getSellerTypeSnapshot());
      t.setConfirmedAt(now);
      t = transactions.save(t);
    }
    audit.log(actorId, "RESERVATION_ASSIGNED", "transaction", t.getId());
    return new AssignmentResult(t, cancelled);
  }

  @Transactional
  public SaleTransaction complete(Long id) {
    User me = current.require();
    SaleTransaction t = require(id);
    requireParticipant(t, me);
    if (!"reserved".equals(t.getStatus())) throw ApiException.badRequest("INVALID_STATUS", "Transakce není ve stavu reserved.");
    // Atomický přechod inzerátu active -> completed pod řádkovým zámkem:
    // souběžné dokončení druhé transakce téhož inzerátu už nenajde aktivní stav.
    Listing listing = listings.findByIdForUpdate(t.getListingId())
            .orElseThrow(() -> ApiException.notFound("LISTING_NOT_FOUND", "Inzerát nenalezen."));
    if (!"active".equals(listing.getStatus())) {
      throw ApiException.conflict("LISTING_NOT_ACTIVE", "Inzerát už byl prodán nebo jinak ukončen.");
    }
    t.setStatus("completed");
    t.setCompletedAt(OffsetDateTime.now()); // completed = znalost provedeni pro DAC7
    if (t.getConfirmedAt() == null) t.setConfirmedAt(t.getCompletedAt());
    SaleTransaction saved = transactions.save(t);

    listing.setStatus("completed");
    listings.save(listing);
    // Případné souběžné rezervace z doby před pravidlem jedné rezervace zrušíme.
    for (SaleTransaction other : transactions.findByListingIdAndStatus(t.getListingId(), "reserved")) {
      if (!other.getId().equals(t.getId())) {
        other.setStatus("cancelled");
        transactions.save(other);
      }
    }

    audit.log(me.getId(), "TRANSACTION_COMPLETED", "transaction", id);
    String buyerName = users.findById(t.getBuyerId()).map(User::getDisplayName)
        .orElse("#" + t.getBuyerId());
    appendSystemMessage(t, me.getId(),
        "Dokončeno — prodáno za " + PriceRules.display(t.getPriceCzk())
            + " kupujícímu " + buyerName + ".");
    return saved;
  }

  @Transactional
  public SaleTransaction cancel(Long id) {
    User me = current.require();
    SaleTransaction t = require(id);
    requireParticipant(t, me);
    if (!"reserved".equals(t.getStatus())) throw ApiException.badRequest("INVALID_STATUS", "Transakce není ve stavu reserved.");
    t.setStatus("cancelled");
    SaleTransaction saved = transactions.save(t);
    audit.log(me.getId(), "TRANSACTION_CANCELLED", "transaction", id);
    appendSystemMessage(t, me.getId(), "Rezervace byla zrušena.");
    return saved;
  }

  /**
   * Odstoupení spotřebitele od smlouvy (§ 1829 OZ). Smí ho učinit jen kupující,
   * jen u obchodníka a jen do 14 dní od dokončení obchodu.
   */
  @Transactional
  public SaleTransaction withdraw(Long id, String reason) {
    User me = current.require();
    SaleTransaction t = require(id);
    if (!t.getBuyerId().equals(me.getId()))
      throw ApiException.forbidden("ONLY_BUYER", "Odstoupit může jen kupující.");
    if (!"completed".equals(t.getStatus()))
      throw ApiException.badRequest("INVALID_STATUS", "Odstoupení je možné jen u dokončeného obchodu.");
    if (!"trader".equals(t.getSellerTypeSnapshot()))
      throw ApiException.badRequest("WITHDRAWAL_NOT_APPLIES", "Právo odstoupení se vztahuje jen na nákupy od obchodníka.");
    if (t.getCompletedAt() == null)
      throw ApiException.badRequest("WITHDRAWAL_NOT_APPLIES", "U obchodu chybí datum dokončení.");
    OffsetDateTime deadline = t.getCompletedAt().plusDays(WITHDRAWAL_DAYS);
    if (OffsetDateTime.now().isAfter(deadline))
      throw ApiException.badRequest("WITHDRAWAL_EXPIRED",
          "Lhůta 14 dní pro odstoupení už uplynula.");
    t.setStatus("withdrawn");
    t.setWithdrawnAt(OffsetDateTime.now());
    t.setWithdrawalReason(reason);
    SaleTransaction saved = transactions.save(t);
    // Odstoupení znamená, že k prodeji nedošlo: inzerát se vrátí do nabídky,
    // pokud kvůli němu neběží jiné dokončené obchody.
    if (!transactions.existsByListingIdAndStatus(t.getListingId(), "completed")) {
      listings.findById(t.getListingId()).ifPresent(listing -> {
        if ("completed".equals(listing.getStatus())) {
          listing.setStatus("active");
          listings.save(listing);
        }
      });
    }
    audit.log(me.getId(), "TRANSACTION_WITHDRAWN", "transaction", id);
    appendSystemMessage(t, me.getId(), "Odstoupení od smlouvy — obchod byl zrušen a inzerát vrácen do nabídky.");
    return saved;
  }

  /** Systémová zpráva do chatu konverzace k danému inzerátu a kupci (pokud existuje). */
  private void appendSystemMessage(SaleTransaction t, Long senderId, String body) {
    Conversation c = conversations
        .findByBuyerIdAndSellerIdAndListingId(t.getBuyerId(), t.getSellerId(), t.getListingId())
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

  /**
   * Právo odstoupení pro danou transakci — používá UI k zobrazení tlačítka i data konce lhůty.
   */
  @Transactional(readOnly = true)
  public Map<String, Object> withdrawalRights(Long id) {
    User me = current.require();
    SaleTransaction t = require(id);
    requireParticipant(t, me);
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("applies", "trader".equals(t.getSellerTypeSnapshot()));
    m.put("days", WITHDRAWAL_DAYS);
    m.put("completedAt", t.getCompletedAt());
    OffsetDateTime deadline = t.getCompletedAt() == null ? null : t.getCompletedAt().plusDays(WITHDRAWAL_DAYS);
    m.put("deadline", deadline);
    m.put("eligible", "completed".equals(t.getStatus()) && deadline != null
        && !OffsetDateTime.now().isAfter(deadline) && "trader".equals(t.getSellerTypeSnapshot()));
    m.put("explanationCs", "trader".equals(t.getSellerTypeSnapshot())
        ? "Nákup od obchodníka — máte " + WITHDRAWAL_DAYS + " dní na odstoupení od smlouvy dle § 1829 OZ."
        : "Nákup od soukromé osoby — právo odstoupení se neuplatní.");
    return m;
  }

  public Map<String, Object> toMap(SaleTransaction t) {
    Long me = current.currentUserId();
    boolean hasReview = reviewRepo.existsByTransactionId(t.getId());
    boolean hasMyReview = me != null && reviewRepo.existsByTransactionIdAndReviewerId(t.getId(), me);
    return toMapInternal(t, listings.findById(t.getListingId()).map(Listing::getTitle).orElse(null),
        hasReview, hasMyReview);
  }

  public Map<String, Object> toMapInternal(SaleTransaction t, String listingTitle,
                                           boolean hasReview, boolean hasMyReview) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", t.getId());
    m.put("listingId", t.getListingId());
    m.put("listingTitle", listingTitle);
    m.put("buyerId", t.getBuyerId());
    m.put("sellerId", t.getSellerId());
    m.put("priceCzk", t.getPriceCzk() == null ? null : t.getPriceCzk().setScale(PriceRules.SCALE));
    m.put("status", t.getStatus());
    m.put("sellerType", t.getSellerTypeSnapshot());
    m.put("completedAt", t.getCompletedAt());
    m.put("withdrawnAt", t.getWithdrawnAt());
    m.put("confirmed", t.getConfirmedAt() != null);
    m.put("confirmedAt", t.getConfirmedAt());
    m.put("role", roleOf(t));
    m.put("hasReview", hasReview);
    m.put("hasMyReview", hasMyReview);
    return m;
  }

  /**
   * Transakce přihlášeného — kupce i prodejce, s volitelným omezením na roli
   * (`?role=buyer|seller`), nejnovější první; pro výběr recenze a přehled stavu obchodu.
   */
  @Transactional(readOnly = true)
  public List<Map<String, Object>> mine(String role) {
    User me = current.require();
    String r = role == null ? "all" : role.toLowerCase();
    if (!Set.of("all", "buyer", "seller").contains(r))
      throw ApiException.badRequest("INVALID_ROLE", "Role musí být buyer, seller nebo all.");
    List<SaleTransaction> all = switch (r) {
      case "buyer" -> transactions.findByBuyerIdOrderByIdDesc(me.getId());
      case "seller" -> transactions.findBySellerIdOrderByIdDesc(me.getId());
      default -> transactions.findByBuyerIdOrSellerIdOrderByIdDesc(me.getId(), me.getId());
    };
    // Dávkově: názvy inzerátů + příznak vlastní recenze jedním dotazem každý (proti N+1).
    var titles = new HashMap<Long, String>();
    listings.findAllById(all.stream().map(SaleTransaction::getListingId).distinct().toList())
        .forEach(l -> titles.put(l.getId(), l.getTitle()));
    var reviewedTx = new HashSet<Long>();
    var myReviewedTx = new HashSet<Long>();
    if (!all.isEmpty()) {
      for (Review rv : reviewRepo.findByTransactionIdIn(
          all.stream().map(SaleTransaction::getId).toList())) {
        reviewedTx.add(rv.getTransactionId());
        if (me.getId().equals(rv.getReviewerId())) myReviewedTx.add(rv.getTransactionId());
      }
    }
    return all.stream()
        .map(t -> toMapInternal(t, titles.get(t.getListingId()),
            reviewedTx.contains(t.getId()), myReviewedTx.contains(t.getId())))
        .toList();
  }

  /**
   * Přehled obchodů — souhrn prodejů a nákupů včetně získaného hodnocení
   * (zadání: „Přehled obchodů prodejce“).
   */
  @Transactional(readOnly = true)
  public Map<String, Object> overview() {
    User me = current.require();
    Long id = me.getId();
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("asSeller", side(id, true));
    out.put("asBuyer", side(id, false));
    return out;
  }

  private Map<String, Object> side(Long userId, boolean seller) {
    Map<String, Object> m = new LinkedHashMap<>();
    var rows = seller ? transactions.countByStatusForSeller(userId) : transactions.countByStatusForBuyer(userId);
    long reserved = 0, completed = 0, cancelled = 0, withdrawn = 0;
    for (Object[] r : rows) {
      String status = String.valueOf(r[0]);
      long n = r[1] instanceof Long v ? v : 0;
      switch (status) {
        case "reserved" -> reserved = n;
        case "completed" -> completed = n;
        case "cancelled" -> cancelled = n;
        case "withdrawn" -> withdrawn = n;
        default -> { /* neznámý stav přeskočit */ }
      }
    }
    m.put("reserved", reserved);
    m.put("completed", completed);
    m.put("cancelled", cancelled);
    m.put("withdrawn", withdrawn);
    var stats = reviewRepo.ratingStats(userId, seller ? Review.ROLE_SELLER : Review.ROLE_BUYER);
    Object[] s = stats.isEmpty() ? null : stats.get(0);
    double avg = s != null && s[0] instanceof Number n ? n.doubleValue() : 0;
    long count = s != null && s[1] instanceof Number n ? n.longValue() : 0;
    if (seller) {
      m.put("revenueCzk", transactions.sumCompletedBySeller(userId));
    }
    m.put("ratingAverage", Math.round(avg * 10.0) / 10.0);
    m.put("ratingCount", count);
    return m;
  }

  private SaleTransaction require(Long id) {
    return transactions.findById(id)
        .orElseThrow(() -> ApiException.notFound("TRANSACTION_NOT_FOUND", "Transakce nenalezena."));
  }

  private void requireParticipant(SaleTransaction t, User me) {
    if (!t.getBuyerId().equals(me.getId()) && !t.getSellerId().equals(me.getId()))
      throw ApiException.forbidden("NOT_PARTICIPANT", "Nejste účastníkem transakce.");
  }

  /** "buyer" | "seller" z pohledu přihlášeného; null, pokud není přihlášen ani účastník. */
  private String roleOf(SaleTransaction t) {
    Long me = current.currentUserId();
    if (me == null) return null;
    if (me.equals(t.getBuyerId())) return "buyer";
    if (me.equals(t.getSellerId())) return "seller";
    return null;
  }
}
