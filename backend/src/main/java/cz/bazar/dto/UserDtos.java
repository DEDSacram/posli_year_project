package cz.bazar.dto;

import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;

/**
 * DTO uživatelů: profil, odznaky, hodnocení, námitky, upozornění, souhlasy,
 * daňový profil a stav ověření obchodníka.
 */
public class UserDtos {

  // ---------- requesty ----------

  public record SellerInfoRequest(
      @Pattern(regexp = "private|trader") String sellerType,
      // Formát IBAN/DOB ověřuje SellerService (mod-97 / věk), ne jen délku.
      @Size(max = 200) String fullName, @Size(max = 20) String dateOfBirth,
      @Size(max = 200) String street, @Size(max = 120) String city,
      @Size(max = 20) String postalCode, @Size(max = 60) String country,
      @Size(max = 30) String taxId, @Size(max = 20) String ico,
      @Size(max = 40) String iban, Boolean selfCertification) {}

  public record LocationUpdateRequest(
      @NotBlank @Size(min = 1, max = 120) String city,
      @NotBlank @Size(max = 20) String postalCode) {}

  public record ConsentCreateRequest(
      @NotBlank @Size(max = 50) String purpose, boolean granted) {}

  public record ReviewCreateRequest(
      @Min(1) @Max(5) int rating,
      @NotBlank @Size(max = 2000) String text) {}

  public record ReviewResponseCreateRequest(@NotBlank @Size(max = 2000) String text) {}

  /** Námitka prodejce proti hodnocení. */
  public record DisputeCreateRequest(
      @NotBlank @Size(min = 10, max = 1000) String reason) {}

  // ---------- odpovědi ----------

  /** Veřejný profil uživatele (bez daňových údajů). */
  public record UserProfileResponse(Long id, String displayName, String sellerType,
                                    OffsetDateTime createdAt) {}

  /** Odznaky prodejce — část statická, část odvozená z historie obchodů. */
  public record BadgesResponse(
      boolean trader, boolean privateSeller, boolean hasDac7Profile, boolean verifiedTrader,
      boolean trustedSeller, boolean highlyRated, boolean experienced, boolean cleanRecord,
      double ratingAverage, long ratingCount, long completedSales) {}

  /** Průměrné hodnocení: average/count = jako prodejce (zpětně kompatibilní), + zvlášť kupující. */
  public record RatingResponse(
      double average, long count, double sellerAverage, long sellerCount,
      double buyerAverage, long buyerCount) {}

  /** Hodnocení obchodu (oboustranné). */
  public record ReviewResponse(
      Long id, Long transactionId, Long reviewerId, Long revieweeId, String revieweeRole,
      Long listingId, short rating, String text, boolean verifiedPurchase,
      String moderationStatus, String responseText, String disputeStatus,
      OffsetDateTime createdAt) {}

  /** Námitka prodejce proti hodnocení. */
  public record DisputeResponse(
      Long id, Long reviewId, Long disputerId, String reason, String status,
      String resolutionNote, OffsetDateTime createdAt, OffsetDateTime resolvedAt) {}

  /** Upozornění v profilu (dnes zlevnění uloženého inzerátu). */
  public record NotificationResponse(
      Long id, String type, Long listingId, String title, BigDecimal oldPriceCzk,
      BigDecimal newPriceCzk, boolean read, OffsetDateTime createdAt) {}

  public record UnreadCountResponse(long unread) {}

  public record MarkReadResponse(Long id, boolean read) {}

  public record MarkAllReadResponse(long marked) {}

  /** Souhlas evidovaný backendem (POST /consents — bez createdAt). */
  public record ConsentResponse(Long id, String purpose, boolean granted) {}

  /** Aktuální stav souhlasů pro každý účel (historie zůstává jen na backendu). */
  public record ConsentStateResponse(Map<String, Boolean> current) {}

  /** Procesní omezení (GDPR čl. 18). */
  public record ProcessingRestrictionResponse(Long userId, boolean restricted) {}

  /** Seznam ID oblíbených inzerátů (GET /favorites/ids). */
  public record FavoriteIdsResponse(List<Long> ids) {}

  /** Výsledek přídání/odebrání z oblíbených. */
  public record FavoriteResponse(boolean favorited, Long listingId) {}

  /** Stav DAC7 prodejce za aktuální rok (práh pro oznamovací povinnost). */
  public record Dac7StatusResponse(long salesCount, BigDecimal totalAmountCzk,
                                   boolean isReportable) {}

  /** Vlastní daňový profil pro předvyplnění formuláře v účtu (dešifrovaný jen vlastníkovi). */
  public record SellerInfoResponse(
      String sellerType, boolean hasProfile, String fullName, String dateOfBirth,
      String street, String city, String postalCode, String country, String taxId,
      String ico, String iban, boolean selfCertification, boolean hasIdDocument) {}

  /** Poloha z daňového profilu pro předvyplnění inzerátu (jen město + PSČ + země). */
  public record SellerLocationResponse(boolean hasProfile, String city, String postalCode,
                                       String country) {}

  /** Stav administrátorového ověření dokladu obchodníka (bez daňových údajů). */
  public record VerificationStateResponse(String status, boolean hasDocument,
                                          OffsetDateTime verifiedAt, String note) {}

  /** Obchodník s nahráným dokladem čekající na rozhodnutí administrátora.
   *  displayName chybí, pokud uživatel mezitím zmizí — proto NON_NULL. */
  public record PendingVerificationResponse(
      Long userId, String status, boolean hasIco, boolean selfCert, OffsetDateTime submittedAt,
      boolean verified, @JsonInclude(JsonInclude.Include.NON_NULL) String displayName) {}

  /** Rozhodnutí administrátora o dokladu obchodníka. */
  public record VerificationDecisionResponse(
      Long userId, String status, boolean verified, String note, OffsetDateTime verifiedAt) {}

  /** Daňový souhrn za rok pro dashboard administrace (GET /admin/dac7/summary). */
  public record Dac7SummaryResponse(
      int year, int sellerCount, long reportableSellerCount, long totalSales,
      BigDecimal totalAmountCzk, long countThreshold, long amountThresholdCzk,
      List<cz.bazar.service.Dac7Service.Row> sellers) {}
}
