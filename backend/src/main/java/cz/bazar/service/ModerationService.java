package cz.bazar.service;

import cz.bazar.domain.ChatMessage;
import cz.bazar.domain.Report;
import cz.bazar.domain.User;
import cz.bazar.dto.ModerationDtos.ModerationChatTargetResponse;
import cz.bazar.dto.ModerationDtos.ModerationListingTargetResponse;
import cz.bazar.dto.ModerationDtos.ModerationMessageResponse;
import cz.bazar.dto.ModerationDtos.ModerationReviewTargetResponse;
import cz.bazar.dto.ModerationDtos.ReportCreateRequest;
import cz.bazar.dto.ModerationDtos.ReportDetailResponse;
import cz.bazar.dto.ModerationDtos.ReportResponse;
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
  public Report report(ReportCreateRequest r) {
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
  private void validateTargetExists(ReportCreateRequest r) {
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

  public List<ReportResponse> queue(int limit) {
    limit = Math.min(Math.max(limit, 1), 50);
    return reports.findByStatusOrderByTrustedFlaggerDescIdAsc("open", PageRequest.of(0, limit)).stream()
        .map(this::toResponse).toList();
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
  public ReportDetailResponse reportDetail(Long id) {
    User admin = current.require();
    Report rep = reports.findById(id)
        .orElseThrow(() -> ApiException.notFound("REPORT_NOT_FOUND", "Hlášení nenalezeno."));
    String reporterName = users.findById(rep.getReporterId())
        .map(User::getDisplayName).orElse(null);
    Object target = switch (rep.getTargetType()) {
      case "listing" -> listingTarget(rep.getTargetId());
      case "review" -> reviewTarget(rep.getTargetId());
      case "chat" -> chatTarget(rep.getTargetId());
      default -> null;
    };
    audit.log(admin.getId(), "MODERATION_REPORT_VIEW", "report", id);
    return new ReportDetailResponse(toResponse(rep), reporterName, target);
  }

  private ModerationListingTargetResponse listingTarget(Long id) {
    return listings.findById(id).map(l -> new ModerationListingTargetResponse(
        l.getId(), l.getTitle(), l.getDescription(),
        l.getPriceCzk() == null ? null : l.getPriceCzk().setScale(PriceRules.SCALE),
        l.getCategory(), l.getConditionValue(), l.getCity(), l.getStatus(), l.getSellerId(),
        users.findById(l.getSellerId()).map(User::getDisplayName).orElse(null),
        l.getCreatedAt())).orElse(null);
  }

  private ModerationReviewTargetResponse reviewTarget(Long id) {
    return reviews.findById(id).map(r -> new ModerationReviewTargetResponse(
        r.getId(), r.getTransactionId(), r.getListingId(),
        listings.findById(r.getListingId()).map(l -> l.getTitle()).orElse(null),
        r.getReviewerId(), users.findById(r.getReviewerId()).map(User::getDisplayName).orElse(null),
        r.getRevieweeId(), users.findById(r.getRevieweeId()).map(User::getDisplayName).orElse(null),
        r.getRevieweeRole(), r.getRating(), r.getText(), r.getModerationStatus(),
        r.getResponseText(), r.getCreatedAt())).orElse(null);
  }

  private ModerationChatTargetResponse chatTarget(Long id) {
    return conversations.findById(id).map(c -> {
      Map<Long, String> names = new HashMap<>();
      List<ChatMessage> rows = messages.findByConversationIdOrderByIdAsc(c.getId());
      rows.stream().map(ChatMessage::getSenderId).distinct().forEach(uid ->
          names.put(uid, users.findById(uid).map(User::getDisplayName).orElse("#" + uid)));
      List<ModerationMessageResponse> msgs = rows.stream().map(msg ->
          new ModerationMessageResponse(msg.getId(), msg.getSenderId(), names.get(msg.getSenderId()),
              msg.getBodyText(), msg.getSentAt(),
              msg.getKind() == null ? ChatMessage.KIND_USER : msg.getKind(),
              msg.getOfferPriceCzk() == null ? null : msg.getOfferPriceCzk().setScale(PriceRules.SCALE),
              msg.getOfferStatus())).toList();
      return new ModerationChatTargetResponse(c.getId(), c.getListingId(),
          listings.findById(c.getListingId()).map(l -> l.getTitle()).orElse(null),
          c.getBuyerId(), users.findById(c.getBuyerId()).map(User::getDisplayName).orElse(null),
          c.getSellerId(), users.findById(c.getSellerId()).map(User::getDisplayName).orElse(null),
          c.getCreatedAt(), c.getHiddenAt(), msgs);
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

  public ReportResponse toResponse(Report r) {
    return new ReportResponse(r.getId(), r.getTargetType(), r.getTargetId(), r.getReporterId(),
        r.getReason(), r.isTrustedFlagger(), r.getStatus(), r.getCreatedAt());
  }
}
