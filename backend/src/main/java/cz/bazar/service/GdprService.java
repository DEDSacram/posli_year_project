package cz.bazar.service;

import cz.bazar.domain.Consent;
import cz.bazar.domain.User;
import cz.bazar.dto.UserDtos.ConsentCreateRequest;
import cz.bazar.dto.UserDtos.ConsentStateResponse;
import cz.bazar.dto.UserDtos.ProcessingRestrictionResponse;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.*;
import cz.bazar.security.TokenRevocationStore;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;
import java.util.function.Function;

@Service
@RequiredArgsConstructor
public class GdprService {
  private final UserRepository users;
  private final SellerTaxProfileRepository profiles;
  private final ListingRepository listings;
  private final ConsentRepository consents;
  private final FavoriteRepository favorites;
  private final SaleTransactionRepository transactions;
  private final ReviewRepository reviews;
  private final ChatMessageRepository messages;
  private final ReportRepository reports;
  private final NotificationRepository notifications;
  private final CurrentUserService current;
  private final AuditService audit;
  private final RefreshTokenTxOps refreshTxOps;
  private final TokenRevocationStore revocations;
  private final EmailCryptoService emails;
  private final KycService kyc;
  private final Dac7ArchiveService archive;
  private final JdbcTemplate jdbc;

  @Transactional
  public Consent consent(ConsentCreateRequest r) {
    User me = current.require();
    if (me.getProcessingRestrictedAt() != null && r.granted()) {
      throw ApiException.conflict("PROCESSING_RESTRICTED",
          "Zpracování je omezeno (GDPR čl. 18) — nelze udělit nový souhlas.");
    }
    Consent c = new Consent();
    c.setUserId(me.getId());
    c.setPurpose(r.purpose());
    c.setGranted(r.granted());
    c.setCreatedAt(OffsetDateTime.now());
    return consents.save(c);
  }

  /**
   * Aktuální stav souhlasů = poslední záznam pro každý účel. Úplná historie
   * zůstává append-only v DB kvůli průkaznosti a je součástí GDPR exportu;
   * uživatelské UI zobrazuje jen aktuální stav.
   */
  public ConsentStateResponse myConsents() {
    User me = current.require();
    var history = consents.findByUserIdOrderByIdDesc(me.getId());
    Map<String, Boolean> current = new LinkedHashMap<>();
    for (Consent c : history) current.putIfAbsent(c.getPurpose(), c.isGranted());
    return new ConsentStateResponse(current);
  }

  /**
   * Export všech osobních údajů uživatele (přenositelnost). Bez limitu řádků,
   * stránkovaně po dávkách. Daňový profil/KYC se nevydává — je držen odděleně
   * pod zákonnou DAC7 povinností; export to výslovně uvádí.
   */
  public Map<String, Object> exportMe() {
    User me = current.require();
    Long uid = me.getId();
    audit.log(uid, "GDPR_EXPORT", "user", uid, "DATA_PORTABILITY", "all_non_dac7_personal_data");
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", uid);
    m.put("email", emails.decrypt(me));
    m.put("displayName", me.getDisplayName());
    m.put("sellerType", me.getSellerType());
    m.put("createdAt", String.valueOf(me.getCreatedAt()));
    m.put("processingRestricted", me.getProcessingRestrictedAt() != null);
    m.put("hasTaxProfile", profiles.findById(uid).isPresent());
    m.put("dac7Notice",
        "Daňový profil, KYC doklad a DAC7 záznamy nejsou součástí tohoto exportu; "
            + "jsou uchovávány po zákonnou dobu podle DAC7. O přístup lze požádat compliance.");
    m.put("consents", consents.findByUserIdOrderByIdDesc(uid).stream().map(c ->
        Map.of("purpose", c.getPurpose(), "granted", c.isGranted(),
            "createdAt", String.valueOf(c.getCreatedAt()))).toList());
    m.put("listings", all(p -> listings.findBySellerIdOrderByIdDesc(uid, p))
        .stream().map(l -> {
          Map<String, Object> x = new LinkedHashMap<>();
          x.put("id", l.getId()); x.put("title", l.getTitle()); x.put("description", l.getDescription());
          x.put("status", l.getStatus());
          x.put("priceCzk", l.getPriceCzk() == null ? null : l.getPriceCzk().setScale(PriceRules.SCALE));
          x.put("category", l.getCategory()); x.put("createdAt", String.valueOf(l.getCreatedAt()));
          return x;
        }).toList());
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
    m.put("reviewsGiven", all(p -> reviews.findByReviewerIdOrderByIdDesc(uid, p)).stream()
        .map(r -> reviewMap(r, false)).toList());
    m.put("reviewsReceived", all(p -> reviews.findByRevieweeIdOrderByIdDesc(uid, p)).stream()
        .map(r -> reviewMap(r, true)).toList());
    m.put("messagesSent", all(p -> messages.findBySenderIdOrderByIdDesc(uid, p)).stream()
        .map(msg -> {
          Map<String, Object> x = new LinkedHashMap<>();
          x.put("id", msg.getId()); x.put("conversationId", msg.getConversationId());
          x.put("bodyText", msg.getBodyText() == null ? "" : msg.getBodyText());
          x.put("sentAt", String.valueOf(msg.getSentAt()));
          return x;
        }).toList());
    m.put("messagesReceived", jdbc.queryForList("""
        select m.id, m.conversation_id, m.sender_id, m.body_text, m.sent_at
        from messages m join conversations c on c.id = m.conversation_id
        where (c.buyer_id = ? or c.seller_id = ?) and m.sender_id <> ?
        order by m.id desc
        """, uid, uid, uid).stream().map(row -> {
          Map<String, Object> x = new LinkedHashMap<>();
          x.put("id", row.get("id")); x.put("conversationId", row.get("conversation_id"));
          x.put("bodyText", row.get("body_text") == null ? "" : row.get("body_text"));
          x.put("sentAt", String.valueOf(row.get("sent_at")));
          return x;
        }).toList());
    m.put("conversations", jdbc.queryForList("""
        select id, listing_id, buyer_id, seller_id, created_at from conversations
        where buyer_id = ? or seller_id = ? order by id desc
        """, uid, uid).stream().map(row -> {
          Map<String, Object> x = new LinkedHashMap<>();
          x.put("id", row.get("id")); x.put("listingId", row.get("listing_id"));
          x.put("buyerId", row.get("buyer_id")); x.put("sellerId", row.get("seller_id"));
          x.put("createdAt", String.valueOf(row.get("created_at")));
          return x;
        }).toList());
    m.put("reservations", jdbc.queryForList("""
        select id, listing_id, buyer_id, seller_id, price_czk, status, created_at,
               confirmed_at, expires_at, closed_at from reservations
        where buyer_id = ? or seller_id = ? order by id desc
        """, uid, uid).stream().map(row -> {
          Map<String, Object> x = new LinkedHashMap<>();
          x.put("id", row.get("id")); x.put("listingId", row.get("listing_id"));
          x.put("buyerId", row.get("buyer_id")); x.put("sellerId", row.get("seller_id"));
          x.put("priceCzk", row.get("price_czk")); x.put("status", row.get("status"));
          x.put("createdAt", String.valueOf(row.get("created_at")));
          x.put("confirmedAt", String.valueOf(row.get("confirmed_at")));
          x.put("expiresAt", String.valueOf(row.get("expires_at")));
          x.put("closedAt", String.valueOf(row.get("closed_at")));
          return x;
        }).toList());
    m.put("disputesFiled", jdbc.queryForList("""
        select id, review_id, reason, status, created_at, resolved_at
        from review_disputes where disputer_id = ? order by id desc
        """, uid).stream().map(row -> {
          Map<String, Object> x = new LinkedHashMap<>();
          x.put("id", row.get("id")); x.put("reviewId", row.get("review_id"));
          x.put("reason", row.get("reason")); x.put("status", row.get("status"));
          x.put("createdAt", String.valueOf(row.get("created_at")));
          x.put("resolvedAt", String.valueOf(row.get("resolved_at")));
          return x;
        }).toList());
    m.put("reportsFiled", all(p -> reports.findByReporterIdOrderByIdDesc(uid, p)).stream()
        .map(r -> Map.of(
            "id", r.getId(), "targetType", r.getTargetType(), "targetId", r.getTargetId(),
            "reason", r.getReason() == null ? "" : r.getReason(), "status", r.getStatus(),
            "createdAt", String.valueOf(r.getCreatedAt()))).toList());
    m.put("notifications", all(p -> notifications.findByUserIdOrderByIdDesc(uid, p)).stream()
        .map(n -> {
          Map<String, Object> x = new LinkedHashMap<>();
          x.put("id", n.getId()); x.put("type", n.getType()); x.put("listingId", n.getListingId());
          x.put("title", n.getTitle());
          x.put("oldPriceCzk", n.getOldPriceCzk() == null ? null : n.getOldPriceCzk().setScale(PriceRules.SCALE));
          x.put("newPriceCzk", n.getNewPriceCzk() == null ? null : n.getNewPriceCzk().setScale(PriceRules.SCALE));
          x.put("readAt", String.valueOf(n.getReadAt()));
          x.put("createdAt", String.valueOf(n.getCreatedAt()));
          return x;
        }).toList());
    return m;
  }

  private Map<String, Object> reviewMap(cz.bazar.domain.Review r, boolean received) {
    Map<String, Object> x = new LinkedHashMap<>();
    x.put("id", r.getId()); x.put("transactionId", r.getTransactionId());
    if (received) x.put("reviewerId", r.getReviewerId()); else x.put("revieweeId", r.getRevieweeId());
    x.put("rating", r.getRating()); x.put("text", r.getText() == null ? "" : r.getText());
    if (received) {
      x.put("moderationStatus", r.getModerationStatus());
      x.put("responseText", r.getResponseText() == null ? "" : r.getResponseText());
    }
    x.put("createdAt", String.valueOf(r.getCreatedAt()));
    return x;
  }

  private <T> List<T> all(Function<Pageable, List<T>> fetcher) {
    List<T> out = new ArrayList<>();
    for (int page = 0; ; page++) {
      List<T> chunk = fetcher.apply(PageRequest.of(page, 500));
      out.addAll(chunk);
      if (chunk.size() < 500) break;
    }
    return out;
  }

  /**
   * Výraz: DAC7 data pro prodejce s dokončenými prodeji se nejdřív zajistí v
   * archivu (spolu s KYC) a teprve pak se živý účet a vše ostatní nevratně smaže.
   * Uživatel bez dokončených prodejů nemá DAC7 hold → maže se vše.
   */
  @Transactional
  public void softDeleteMe() {
    Long uid = current.requireId();
    User me = users.findByIdForUpdate(uid)
        .orElseThrow(() -> ApiException.unauthorized("UNAUTHORIZED", "Uživatel neexistuje."));
    Integer dac7Year = archive.ensureUserArchived(uid);
    if (dac7Year != null) {
      kyc.archiveLiveForUser(uid, dac7Year, archive.retentionUntil(dac7Year));
    } else {
      kyc.purgeForUser(uid);
    }

    // živý daňový profil už není potřeba (archiv je oddělený a nezávislý)
    profiles.findById(uid).ifPresent(profiles::delete);
    favorites.deleteByUserId(uid);
    notifications.deleteByUserId(uid);

    // smazat uživatelův obsah, který není DAC7 důkaz
    jdbc.update("delete from reservations where buyer_id = ? or seller_id = ?", uid, uid);
    jdbc.update("delete from messages where sender_id = ?", uid);
    jdbc.update("delete from reports where reporter_id = ?", uid);
    jdbc.update("delete from review_disputes where disputer_id = ?", uid);
    jdbc.update("delete from reviews where reviewer_id = ? or reviewee_id = ?", uid, uid);
    jdbc.update("""
        delete from listing_images where listing_id in (select id from listings where seller_id = ?)
        """, uid);
    jdbc.update("""
        update listings set title = 'Smazaný inzerát', description = '', city = '',
                            lat = null, lon = null,
                            status = case when status = 'active' then 'deleted' else status end
        where seller_id = ?
        """, uid);

    me.setDeletedAt(OffsetDateTime.now());
    me.setDisplayName("Smazaný uživatel");
    me.setPasswordHash("!deleted-" + UUID.randomUUID());
    me.setEmailEnc(null);
    me.setEmailBidx(null);
    me.setEmailBidxKeyVersion(null);
    me.getRoles().clear();
    me.setProcessingRestrictedAt(null);
    me.setBlockedAt(null);
    me.setBlockReason(null);
    long nextVersion = me.getAuthVersion() + 1;
    me.setAuthVersion(nextVersion);
    users.save(me);
    refreshTxOps.revokeAllForUserInTx(me);
    revocations.revokeUser(uid, TokenRevocationStore.REASON_DELETED);
    revocations.setAuthVersion(uid, nextVersion);
    audit.log(uid, "GDPR_ACCOUNT_DELETED", "user", uid, "ERASURE",
        dac7Year == null ? "no_dac7_hold;all_live_data_deleted" : "dac7_hold_year=" + dac7Year);
  }

  /** Procesní omezení (GDPR čl. 18) — blokuje neesenciální zpracování. */
  @Transactional
  public ProcessingRestrictionResponse setProcessingRestriction(Long userId, boolean restricted) {
    User actor = current.require();
    User target = users.findByIdForUpdate(userId)
        .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "Uživatel nenalezen."));
    target.setProcessingRestrictedAt(restricted ? OffsetDateTime.now() : null);
    users.save(target);
    audit.log(actor.getId(), "PROCESSING_RESTRICTION_UPDATED", "user", userId, "GDPR_ART_18",
        "restricted=" + restricted);
    return new ProcessingRestrictionResponse(userId, restricted);
  }
}
