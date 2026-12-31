package cz.bazar.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Set;

/** DTO moderace obsahu, správy uživatelů administrátorem a auditní stopy. */
public class ModerationDtos {

  // ---------- requesty ----------

  public record ReportCreateRequest(
      @Pattern(regexp = "listing|review|chat") @NotBlank String targetType,
      @NotNull Long targetId, @NotBlank @Size(min = 1, max = 1000) String reason) {}

  /** Rozhodnutí administrátora: uphold = námitka oprávněná, reject = zamítnuta. */
  public record DisputeResolveRequest(
      @Pattern(regexp = "uphold|reject") @NotBlank String decision,
      @Size(max = 1000) String note) {}

  /** Rozhodnutí administrátora o dokladu obchodníka. */
  public record VerificationDecisionRequest(@NotBlank @Size(max = 500) String note) {}

  /** Blokace účtu administrátorem. */
  public record BlockRequest(@Size(max = 500) String reason) {}

  /** Změna procesního omezení (GDPR čl. 18). */
  public record RestrictionUpdateRequest(boolean restricted) {}

  /** Přidělení rolí uživateli (jen ADMIN). Prázdná množina = běžný uživatel. */
  public record RolesUpdateRequest(
      @NotNull @Size(max = 4) Set<@Pattern(regexp = "SUPPORT|COMPLIANCE|FINANCE|ADMIN") String> roles) {}

  // ---------- odpovědi ----------

  /** Hlášení obsahu (fronta moderace i výsledek POST /moderation/reports). */
  public record ReportResponse(
      Long id, String targetType, Long targetId, Long reporterId, String reason,
      boolean trustedFlagger, String status, OffsetDateTime createdAt) {}

  /** Detail hlášení: hlášení + jméno nahlásitele + obsah cíle (tvar se liší podle typu). */
  public record ReportDetailResponse(
      ReportResponse report,
      @JsonInclude(JsonInclude.Include.NON_NULL) String reporterName,
      Object target) {}

  public record ModerationListingTargetResponse(
      Long id, String title, String description, BigDecimal priceCzk, String category,
      String condition, String city, String status, Long sellerId, String sellerName,
      OffsetDateTime createdAt) {}

  public record ModerationReviewTargetResponse(
      Long id, Long transactionId, Long listingId, String listingTitle, Long reviewerId,
      String reviewerName, Long revieweeId, String revieweeName, String revieweeRole,
      short rating, String text, String moderationStatus, String responseText,
      OffsetDateTime createdAt) {}

  public record ModerationChatTargetResponse(
      Long id, Long listingId, String listingTitle, Long buyerId, String buyerName,
      Long sellerId, String sellerName, OffsetDateTime createdAt, OffsetDateTime hiddenAt,
      List<ModerationMessageResponse> messages) {}

  /** Zpráva v přepisu konverzace pro moderaci (bez conversationId, se jménem odesílatele). */
  public record ModerationMessageResponse(
      Long id, Long senderId, String senderName, String bodyText, OffsetDateTime sentAt,
      String kind, BigDecimal offerPriceCzk, String offerStatus) {}

  /** Fronta otevřených námitek + počet otevřených (GET /admin/disputes). */
  public record DisputeQueueResponse(List<UserDtos.DisputeResponse> data, long openCount) {}

  /** Záznam auditní stopy. */
  public record AuditResponse(
      Long id, Long actorId, String actorRole, String action, String targetType, Long targetId,
      String purpose, String fields, OffsetDateTime createdAt) {}

  /** Uživatel v administraci (e-mail je maskovaný). */
  public record AdminUserResponse(
      Long id, String email, String displayName, String sellerType, boolean isAdmin,
      List<String> roles, boolean blocked, String blockReason, boolean deleted,
      boolean processingRestricted, OffsetDateTime createdAt) {}

  /** Výpis uživatelů pro administraci — stránkovaný + id administrátora, který četl. */
  public record AdminUsersPageResponse(
      List<AdminUserResponse> data, String nextCursor, Long readBy) {}

  /** Výsledek rotace DEK (GET/POST /admin/encryption/*). */
  public record RotateDekResponse(long newActiveKeyId) {}
}
