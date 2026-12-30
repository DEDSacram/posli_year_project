package cz.bazar.service;

import cz.bazar.domain.Consent;
import cz.bazar.domain.Listing;
import cz.bazar.domain.Reservation;
import cz.bazar.domain.User;
import cz.bazar.dto.Dtos.*;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.*;
import cz.bazar.security.TokenRevocationStore;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class GdprService {
  private final UserRepository users;
  private final SellerTaxProfileRepository profiles;
  private final ListingRepository listings;
  private final ConsentRepository consents;
  private final FavoriteRepository favorites;
  private final SaleTransactionRepository transactions;
  private final ReservationRepository reservations;
  private final ReviewRepository reviews;
  private final ChatMessageRepository messages;
  private final ReportRepository reports;
  private final NotificationRepository notifications;
  private final CurrentUserService current;
  private final AuditService audit;
  private final RefreshTokenTxOps refreshTxOps;
  private final TokenRevocationStore revocations;

  @Transactional
  public Consent consent(ConsentCreate r) {
    User me = current.require();
    Consent c = new Consent();
    c.setUserId(me.getId());
    c.setPurpose(r.purpose());
    c.setGranted(r.granted());
    c.setCreatedAt(OffsetDateTime.now());
    return consents.save(c);
  }

  /**
   * Aktuální stav souhlasů (poslední záznam pro každý účel) a úplná historie změn.
   * Historie zůstává append-only kvůli průkaznosti, UI ale zobrazuje jen aktuální stav.
   */
  public Map<String, Object> myConsents() {
    User me = current.require();
    var history = consents.findByUserIdOrderByIdDesc(me.getId());
    Map<String, Boolean> current = new LinkedHashMap<>();
    for (Consent c : history) current.putIfAbsent(c.getPurpose(), c.isGranted());
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("current", current);
    m.put("history", history.stream().map(c -> {
      Map<String, Object> row = new LinkedHashMap<>();
      row.put("id", c.getId());
      row.put("purpose", c.getPurpose());
      row.put("granted", c.isGranted());
      row.put("createdAt", String.valueOf(c.getCreatedAt()));
      return row;
    }).toList());
    return m;
  }

  /**
   * Export osobních údajů uživatele (přenositelnost). Neobsahuje hash hesla
   * ani daňový profil — ten se uchovává ze samostatného právního titulu (DAC7)
   * a do exportu se proto nevydává; samotná existence profilu je uvedena.
   */
  public Map<String, Object> exportMe() {
    User me = current.require();
    Long uid = me.getId();
    var big = PageRequest.of(0, 10000);
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", uid);
    m.put("email", me.getEmail());
    m.put("displayName", me.getDisplayName());
    m.put("sellerType", me.getSellerType());
    m.put("createdAt", String.valueOf(me.getCreatedAt()));
    m.put("hasTaxProfile", profiles.findById(uid).isPresent());
    m.put("consents", consents.findByUserIdOrderByIdDesc(uid).stream().map(c ->
        Map.of("purpose", c.getPurpose(), "granted", c.isGranted(),
            "createdAt", String.valueOf(c.getCreatedAt()))).toList());
    m.put("listings", listings.findBySellerIdOrderByIdDesc(uid, big)
        .stream().map(l -> Map.of(
            "id", l.getId(), "title", l.getTitle(), "status", l.getStatus(),
            "priceCzk", l.getPriceCzk() == null ? null : l.getPriceCzk().setScale(PriceRules.SCALE),
            "category", l.getCategory(),
            "createdAt", String.valueOf(l.getCreatedAt()))).toList());
    m.put("favorites", favorites.findByUserIdOrderByIdDesc(uid).stream()
        .map(f -> f.getListingId()).toList());
    m.put("transactions", transactions.findByBuyerIdOrSellerIdOrderByIdDesc(uid, uid).stream()
        .map(t -> {
          Map<String, Object> x = new LinkedHashMap<>();
          x.put("id", t.getId());
          x.put("listingId", t.getListingId());
          x.put("buyerId", t.getBuyerId());
          x.put("sellerId", t.getSellerId());
          x.put("priceCzk", t.getPriceCzk() == null ? null : t.getPriceCzk().setScale(PriceRules.SCALE));
          x.put("status", t.getStatus());
          x.put("sellerType", t.getSellerTypeSnapshot());
          x.put("completedAt", String.valueOf(t.getCompletedAt()));
          x.put("withdrawnAt", String.valueOf(t.getWithdrawnAt()));
          x.put("role", uid.equals(t.getBuyerId()) ? "buyer" : "seller");
          return x;
        }).toList());
    m.put("reviewsGiven", reviews.findByReviewerIdOrderByIdDesc(uid, big).stream()
        .map(r -> Map.of(
            "id", r.getId(), "transactionId", r.getTransactionId(),
            "revieweeId", r.getRevieweeId(), "rating", r.getRating(),
            "text", r.getText() == null ? "" : r.getText(),
            "createdAt", String.valueOf(r.getCreatedAt()))).toList());
    m.put("reviewsReceived", reviews.findByRevieweeIdOrderByIdDesc(uid, big).stream()
        .map(r -> Map.of(
            "id", r.getId(), "transactionId", r.getTransactionId(),
            "reviewerId", r.getReviewerId(), "rating", r.getRating(),
            "text", r.getText() == null ? "" : r.getText(),
            "moderationStatus", r.getModerationStatus(),
            "responseText", r.getResponseText() == null ? "" : r.getResponseText(),
            "createdAt", String.valueOf(r.getCreatedAt()))).toList());
    m.put("messagesSent", messages.findBySenderIdOrderByIdDesc(uid, big).stream()
        .map(msg -> Map.of(
            "id", msg.getId(), "conversationId", msg.getConversationId(),
            "bodyText", msg.getBodyText() == null ? "" : msg.getBodyText(),
            "sentAt", String.valueOf(msg.getSentAt()))).toList());
    m.put("reportsFiled", reports.findByReporterIdOrderByIdDesc(uid, big).stream()
        .map(r -> Map.of(
            "id", r.getId(), "targetType", r.getTargetType(), "targetId", r.getTargetId(),
            "reason", r.getReason() == null ? "" : r.getReason(), "status", r.getStatus(),
            "createdAt", String.valueOf(r.getCreatedAt()))).toList());
    m.put("notifications", notifications.findByUserIdOrderByIdDesc(uid, big).stream()
        .map(n -> {
          Map<String, Object> x = new LinkedHashMap<>();
          x.put("id", n.getId());
          x.put("type", n.getType());
          x.put("listingId", n.getListingId());
          x.put("title", n.getTitle());
          x.put("oldPriceCzk", n.getOldPriceCzk() == null ? null : n.getOldPriceCzk().setScale(PriceRules.SCALE));
          x.put("newPriceCzk", n.getNewPriceCzk() == null ? null : n.getNewPriceCzk().setScale(PriceRules.SCALE));
          x.put("readAt", String.valueOf(n.getReadAt()));
          x.put("createdAt", String.valueOf(n.getCreatedAt()));
          return x;
        }).toList());
    return m;
  }

  /**
   * Výmaz účtu: identita se anonymizuje (e-mail se uvolní pro novou registraci),
   * aktivní inzeráty zmizí z nabídky a otevřené rezervace se zruší. Daňový profil,
   * historie obchodů a zprávy protistran zůstávají ze zákonné retence (DAC7) —
   * viz README, kapitola Legislativa. Výmaz se zapisuje do audit logu.
   */
  @Transactional
  public void softDeleteMe() {
    Long uid = current.requireId();
    // Stejný zámek uživatele jako refresh rotace: po smazání nesmí vzniknout nová session.
    User me = users.findByIdForUpdate(uid)
        .orElseThrow(() -> ApiException.unauthorized("UNAUTHORIZED", "Uživatel neexistuje."));
    audit.log(uid, "GDPR_ACCOUNT_DELETED", "user", uid);

    OffsetDateTime now = OffsetDateTime.now();
    for (Reservation r : reservations.findActiveForUser(uid, ReservationService.ACTIVE)) {
      r.setStatus(Reservation.CANCELLED);
      r.setClosedAt(now);
      reservations.save(r);
    }
    for (Listing l : listings.findBySellerId(uid)) {
      if ("active".equals(l.getStatus())) {
        l.setStatus("deleted");
        listings.save(l);
      }
    }
    favorites.deleteByUserId(uid);
    notifications.deleteByUserId(uid);

    me.setDeletedAt(OffsetDateTime.now());
    me.setDisplayName("Smazaný uživatel");
    me.setEmail("deleted-" + uid + "@deleted.invalid");
    users.save(me);
    // Access tokeny se už neověřují podle e-mailu ani DB; smazání musí být revokace.
    refreshTxOps.revokeAllForUserInTx(me);
    revocations.revokeUser(uid, TokenRevocationStore.REASON_DELETED);
  }
}
