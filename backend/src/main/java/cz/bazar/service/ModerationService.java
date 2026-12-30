package cz.bazar.service;

import cz.bazar.domain.ChatMessage;
import cz.bazar.domain.Conversation;
import cz.bazar.domain.Listing;
import cz.bazar.domain.Report;
import cz.bazar.domain.Review;
import cz.bazar.domain.User;
import cz.bazar.dto.Dtos.*;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.*;
import cz.bazar.security.ApiRateLimiter;
import cz.bazar.security.RateLimitProperties;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.OffsetDateTime;
import java.util.*;

@Service
@RequiredArgsConstructor
public class ModerationService {
  private final ReportRepository reports;
  private final ListingRepository listings;
  private final ReviewRepository reviews;
  private final ConversationRepository conversations;
  private final ChatMessageRepository messages;
  private final UserRepository users;
  private final CurrentUserService current;
  private final AuditService audit;
  private final ApiRateLimiter rateLimiter;
  private final RateLimitProperties limits;

  @Transactional
  public Report report(ReportCreate r) {
    User me = current.require();
    rateLimiter.check("report:" + me.getId(), limits.getReport(), "Příliš mnoho hlášení. Zkuste to později.");
    validateTargetExists(r);
    Report rep = new Report();
    rep.setTargetType(r.targetType());
    rep.setTargetId(r.targetId());
    rep.setReporterId(me.getId());
    rep.setReason(r.reason());
    // DSA trusted flagger určuje server, ne klient: admin nebo ověřená historie
    // (alespoň TRUSTED_MIN_REMOVALS dřívějších hlášení vedoucích k takedownu).
    rep.setTrustedFlagger(isTrustedFlagger(me));
    rep.setStatus("open");
    rep.setCreatedAt(OffsetDateTime.now());
    return reports.save(rep);
  }

  /** Cíl hlášení musí skutečně existovat — fronta nemá řešit neexistující obsah. */
  private void validateTargetExists(ReportCreate r) {
    String type = r.targetType() == null ? "" : r.targetType();
    boolean exists = switch (type) {
      case "listing" -> listings.existsById(r.targetId());
      case "review" -> reviews.existsById(r.targetId());
      case "chat" -> conversations.existsById(r.targetId());
      default -> throw ApiException.badRequest("INVALID_TARGET", "Neplatný typ cíle hlášení.");
    };
    if (!exists) {
      throw ApiException.notFound("TARGET_NOT_FOUND", "Nahlašovaný obsah neexistuje.");
    }
  }

  /** Hranice důvěryhodnosti nahlašovatele (úspěšné takedowny). */
  public static final long TRUSTED_MIN_REMOVALS = 3L;

  public boolean isTrustedFlagger(User reporter) {
    if (reporter.hasAnyRole("ADMIN", "SUPPORT")) return true;
    return reports.countByReporterIdAndStatus(reporter.getId(), "removed") >= TRUSTED_MIN_REMOVALS;
  }

  public List<Map<String, Object>> queue(int limit) {
    limit = Math.min(Math.max(limit, 1), 50);
    return reports.findByStatusOrderByTrustedFlaggerDescIdAsc("open", PageRequest.of(0, limit)).stream()
        .map(this::toMap).toList();
  }

  @Transactional
  public Report decide(Long id, String decision) {
    User admin = current.require();
    Report rep = reports.findById(id)
        .orElseThrow(() -> ApiException.notFound("REPORT_NOT_FOUND", "Hlášení nenalezeno."));
    if (!"approve".equals(decision) && !"remove".equals(decision)) {
      throw ApiException.badRequest("INVALID_DECISION", "Rozhodnutí musí být approve nebo remove.");
    }
    if (!"open".equals(rep.getStatus())) {
      throw ApiException.conflict("REPORT_ALREADY_DECIDED", "O tomto hlášení už bylo rozhodnuto.");
    }
    if ("remove".equals(decision)) {
      applyTakedown(rep);
      rep.setStatus("removed");
    } else {
      rep.setStatus("approved");
    }
    audit.log(admin.getId(), "MODERATION_" + decision.toUpperCase(), rep.getTargetType(), rep.getTargetId());
    return reports.save(rep);
  }

  /**
   * Detail hlášení pro administrátora: samotné hlášení + obsah nahlášeného cíle,
   * aby šlo rozhodnout (u chatu celý přepis zpráv i skryté konverzace).
   */
  @Transactional
  public Map<String, Object> reportDetail(Long id) {
    User admin = current.require();
    Report rep = reports.findById(id)
        .orElseThrow(() -> ApiException.notFound("REPORT_NOT_FOUND", "Hlášení nenalezeno."));
    Map<String, Object> out = new LinkedHashMap<>();
    out.put("report", toMap(rep));
    users.findById(rep.getReporterId())
        .ifPresent(u -> out.put("reporterName", u.getDisplayName()));
    out.put("target", switch (rep.getTargetType()) {
      case "listing" -> listingTarget(rep.getTargetId());
      case "review" -> reviewTarget(rep.getTargetId());
      case "chat" -> chatTarget(rep.getTargetId());
      default -> null;
    });
    audit.log(admin.getId(), "MODERATION_REPORT_VIEW", "report", id);
    return out;
  }

  private Map<String, Object> listingTarget(Long id) {
    return listings.findById(id).map(l -> {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", l.getId());
      m.put("title", l.getTitle());
      m.put("description", l.getDescription());
      m.put("priceCzk", l.getPriceCzk() == null ? null : l.getPriceCzk().setScale(PriceRules.SCALE));
      m.put("category", l.getCategory());
      m.put("condition", l.getConditionValue());
      m.put("city", l.getCity());
      m.put("status", l.getStatus());
      m.put("sellerId", l.getSellerId());
      m.put("sellerName", users.findById(l.getSellerId()).map(User::getDisplayName).orElse(null));
      m.put("createdAt", l.getCreatedAt());
      return m;
    }).orElse(null);
  }

  private Map<String, Object> reviewTarget(Long id) {
    return reviews.findById(id).map(r -> {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", r.getId());
      m.put("transactionId", r.getTransactionId());
      m.put("listingId", r.getListingId());
      m.put("listingTitle", listings.findById(r.getListingId()).map(l -> l.getTitle()).orElse(null));
      m.put("reviewerId", r.getReviewerId());
      m.put("reviewerName", users.findById(r.getReviewerId()).map(User::getDisplayName).orElse(null));
      m.put("revieweeId", r.getRevieweeId());
      m.put("revieweeName", users.findById(r.getRevieweeId()).map(User::getDisplayName).orElse(null));
      m.put("revieweeRole", r.getRevieweeRole());
      m.put("rating", r.getRating());
      m.put("text", r.getText());
      m.put("moderationStatus", r.getModerationStatus());
      m.put("responseText", r.getResponseText());
      m.put("createdAt", r.getCreatedAt());
      return m;
    }).orElse(null);
  }

  private Map<String, Object> chatTarget(Long id) {
    return conversations.findById(id).map(c -> {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("id", c.getId());
      m.put("listingId", c.getListingId());
      m.put("listingTitle", listings.findById(c.getListingId()).map(l -> l.getTitle()).orElse(null));
      m.put("buyerId", c.getBuyerId());
      m.put("buyerName", users.findById(c.getBuyerId()).map(User::getDisplayName).orElse(null));
      m.put("sellerId", c.getSellerId());
      m.put("sellerName", users.findById(c.getSellerId()).map(User::getDisplayName).orElse(null));
      m.put("createdAt", c.getCreatedAt());
      m.put("hiddenAt", c.getHiddenAt());
      Map<Long, String> names = new HashMap<>();
      List<ChatMessage> rows = messages.findByConversationIdOrderByIdAsc(c.getId());
      rows.stream().map(ChatMessage::getSenderId).distinct().forEach(uid ->
          names.put(uid, users.findById(uid).map(User::getDisplayName).orElse("#" + uid)));
      List<Map<String, Object>> msgs = rows.stream().map(msg -> {
        Map<String, Object> x = new LinkedHashMap<>();
        x.put("id", msg.getId());
        x.put("senderId", msg.getSenderId());
        x.put("senderName", names.get(msg.getSenderId()));
        x.put("bodyText", msg.getBodyText());
        x.put("sentAt", msg.getSentAt());
        x.put("kind", msg.getKind() == null ? ChatMessage.KIND_USER : msg.getKind());
        x.put("offerPriceCzk", msg.getOfferPriceCzk() == null
            ? null : msg.getOfferPriceCzk().setScale(PriceRules.SCALE));
        x.put("offerStatus", msg.getOfferStatus());
        return x;
      }).toList();
      m.put("messages", msgs);
      return m;
    }).orElse(null);
  }

  /** Bezodkladny takedown: server primo cte obsah a rozhodne. */
  private void applyTakedown(Report rep) {
    switch (rep.getTargetType()) {
      case "listing" -> listings.findById(rep.getTargetId()).ifPresent(l -> {
        l.setStatus("removed");
        listings.save(l);
      });
      case "review" -> reviews.findById(rep.getTargetId()).ifPresent(r -> {
        r.setModerationStatus("removed");
        reviews.save(r);
      });
      // Chat takedown: konverzaci skryjeme (obsah zpráv zůstává v DB pro audit/důkaz,
      // API ji účastníkům nezobrazí a nepůjde do ní dál psát).
      case "chat" -> conversations.findById(rep.getTargetId()).ifPresent(c -> {
        c.setHiddenAt(OffsetDateTime.now());
        conversations.save(c);
      });
      default -> throw ApiException.badRequest("INVALID_TARGET", "Neplatný typ cíle.");
    }
  }

  public Map<String, Object> toMap(Report r) {
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("id", r.getId());
    m.put("targetType", r.getTargetType());
    m.put("targetId", r.getTargetId());
    m.put("reporterId", r.getReporterId());
    m.put("reason", r.getReason());
    m.put("trustedFlagger", r.isTrustedFlagger());
    m.put("status", r.getStatus());
    m.put("createdAt", r.getCreatedAt());
    return m;
  }
}
