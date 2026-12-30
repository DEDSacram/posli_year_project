package cz.bazar.dto;

import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

public class Dtos {
  public record RegisterRequest(
      @Email @NotBlank @Size(max = 254) String email,
      @Size(min = 8, max = 128) @NotBlank String password,
      @Size(min = 1, max = 100) @NotBlank String displayName,
      @Pattern(regexp = "private|trader") @NotBlank String sellerType) {}

  public record LoginRequest(@Email @NotBlank String email, @NotBlank String password) {}
  public record AuthResponse(Long id, String token, String refreshToken) {}
  /** Token může chybět v těle — web ho posílá httpOnly cookie (viz AuthController). */
  public record RefreshRequest(@Size(max = 4096) String refreshToken) {}
  public record ChangePasswordRequest(
      @NotBlank @Size(max = 128) String currentPassword,
      @NotBlank @Size(min = 8, max = 128) String newPassword) {}

  public record SellerInfoRequest(
      @Pattern(regexp = "private|trader") String sellerType,
      // Formát IBAN/DOB ověřuje SellerService (mod-97 / věk), ne jen délku.
      @Size(max = 200) String fullName, @Size(max = 20) String dateOfBirth,
      @Size(max = 200) String street, @Size(max = 120) String city,
      @Size(max = 20) String postalCode, @Size(max = 60) String country,
      @Size(max = 30) String taxId, @Size(max = 20) String ico,
      @Size(max = 40) String iban, Boolean selfCertification) {}

  public record Dac7Status(long salesCount, BigDecimal totalAmountCzk, boolean isReportable) {}

  public record ListingCreate(
      @NotBlank @Size(min = 1, max = 200) String title,
      @NotBlank @Size(min = 1, max = 10000) String description,
      @NotNull @DecimalMin("0.01") @DecimalMax("100000000.00")
      @Digits(integer = 9, fraction = 2) BigDecimal priceCzk,
      @NotBlank @Size(min = 1, max = 50) String category,
      @NotBlank @Size(min = 1, max = 50) String condition,
      @NotBlank @Size(min = 1, max = 120) String city,
      Double lat, Double lon) {}

  public record ListingUpdate(
      @Size(min = 1, max = 200) String title,
      @Size(min = 1, max = 10000) String description,
      @DecimalMin("0.01") @DecimalMax("100000000.00")
      @Digits(integer = 9, fraction = 2) BigDecimal priceCzk,
      @Size(min = 1, max = 50) String category,
      @Size(min = 1, max = 50) String condition,
      @Size(min = 1, max = 120) String city,
      Double lat, Double lon) {}

  public record RightsInfo(boolean withdrawalApplies, String sellerType, String explanationCs) {}

  public record TransactionCreate(@NotNull Long listingId) {}
  public record WithdrawalRequest(@Size(max = 500) String reason) {}
  public record ReviewCreate(@Min(1) @Max(5) int rating,
                             @NotBlank @Size(max = 2000) String text) {}
  public record ReviewResponseCreate(@NotBlank @Size(max = 2000) String text) {}

  /** Námitka prodejce proti hodnocení. */
  public record DisputeCreate(@NotBlank @Size(min = 10, max = 1000) String reason) {}
  /** Rozhodnutí administrátora: uphold = námitka oprávněná, reject = zamítnuta. */
  public record DisputeResolve(@Pattern(regexp = "uphold|reject") @NotBlank String decision,
                               @Size(max = 1000) String note) {}

  public record ConversationCreate(@NotNull Long listingId) {}
  /** Zpráva; pokud je vyplněná `offerPriceCzk`, jde o strukturovanou nabídku ceny. */
  public record MessageCreate(
      @NotNull Long conversationId,
      @Size(max = 8192) String bodyText,
      @DecimalMin("0.01") @DecimalMax("100000000.00") @Digits(integer = 9, fraction = 2)
      BigDecimal offerPriceCzk) {}

  public record ReportCreate(
      @Pattern(regexp = "listing|review|chat") @NotBlank String targetType,
      @NotNull Long targetId, @NotBlank @Size(min = 1, max = 1000) String reason) {}

  public record ConsentCreate(@NotBlank @Size(max = 50) String purpose, boolean granted) {}

  public record LocationUpdate(@NotBlank @Size(min = 1, max = 120) String city,
                               @NotBlank @Size(max = 20) String postalCode) {}

  /** Rozhodnutí administrátora o dokladu obchodníka. */
  public record VerificationDecision(@NotBlank @Size(max = 500) String note) {}

  /** Blokace účtu administrátorem. */
  public record BlockRequest(@Size(max = 500) String reason) {}

  public record RestrictionUpdate(boolean restricted) {}

  /** Přidělení rolí uživateli (jen ADMIN). Prázdná množina = běžný uživatel. */
  public record RolesUpdate(
      @NotNull @Size(max = 4) java.util.Set<
          @Pattern(regexp = "SUPPORT|COMPLIANCE|FINANCE|ADMIN") String> roles) {}

  public record Page<T>(List<T> data, String nextCursor) {}
}
