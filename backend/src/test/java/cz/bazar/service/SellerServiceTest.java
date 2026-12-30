package cz.bazar.service;

import cz.bazar.crypto.envelope.TestSupport;
import cz.bazar.domain.SellerTaxProfile;
import cz.bazar.domain.User;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.ListingRepository;
import cz.bazar.repository.SaleTransactionRepository;
import cz.bazar.repository.SellerTaxProfileRepository;
import cz.bazar.repository.UserRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.mock.web.MockMultipartFile;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.OffsetDateTime;
import java.util.Optional;

import static org.assertj.core.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.*;

/** Ověřování obchodníků (DSA): rozhodnutí administrátora a jeho důsledky. */
class SellerServiceTest {

  private SellerTaxProfileRepository profiles;
  private UserRepository users;
  private CurrentUserService current;
  private AuditService audit;
  private ListingRepository listingRepo;
  private SellerService service;
  private cz.bazar.crypto.envelope.EnvelopeCryptoService crypto;
  private KycService kyc;
  private cz.bazar.security.SignedUrlService signedUrls;
  private Dac7ArchiveService dac7Archive;

  @BeforeEach
  void setUp() {
    profiles = mock(SellerTaxProfileRepository.class);
    users = mock(UserRepository.class);
    current = mock(CurrentUserService.class);
    audit = mock(AuditService.class);
    listingRepo = mock(ListingRepository.class);
    crypto = TestSupport.newEnvelopeCrypto();
    kyc = mock(KycService.class);
    signedUrls = mock(cz.bazar.security.SignedUrlService.class);
    dac7Archive = mock(Dac7ArchiveService.class);
    lenient().when(kyc.hasLive(5L)).thenReturn(true);
    stubYear(0, BigDecimal.ZERO);
    service = new SellerService(profiles, users, mock(SaleTransactionRepository.class),
        listingRepo, crypto, current, audit, kyc, dac7Archive, signedUrls);
  }

  private User trader(Long id) {
    User u = new User();
    u.setId(id);
    u.setDisplayName("Obchodník");
    u.setSellerType("trader");
    return u;
  }

  /** Profil obchodníka s dokladem, který čeká na rozhodnutí. */
  private SellerTaxProfile pendingProfile(Long userId) {
    SellerTaxProfile p = new SellerTaxProfile();
    p.setUserId(userId);
    p.setFullName("Obchodník".getBytes(StandardCharsets.UTF_8));
    p.setIban("iban".getBytes(StandardCharsets.UTF_8));
    p.setIco("12345678".getBytes(StandardCharsets.UTF_8));
    p.setSelfCert(true);
    p.applyVerificationStatus(SellerTaxProfile.STATUS_PENDING);
    return p;
  }

  @Test
  void adminApprovesTraderDocument() {
    when(current.require()).thenReturn(new User());
    when(users.findById(5L)).thenReturn(Optional.of(trader(5L)));
    SellerTaxProfile p = pendingProfile(5L);
    when(profiles.findById(5L)).thenReturn(Optional.of(p));

    var out = service.decideVerification(5L, true, "doklad v pořádku");

    assertThat(out).containsEntry("status", SellerTaxProfile.STATUS_VERIFIED)
        .containsEntry("verified", true);
    assertThat(p.isVerified()).isTrue();
    assertThat(p.getVerifiedAt()).isNotNull();
    verify(audit).log(any(), eq("TRADER_VERIFICATION_APPROVED"), eq("user"), eq(5L));
  }

  @Test
  void adminRejectsTraderDocument() {
    when(current.require()).thenReturn(new User());
    when(users.findById(5L)).thenReturn(Optional.of(trader(5L)));
    SellerTaxProfile p = pendingProfile(5L);
    when(profiles.findById(5L)).thenReturn(Optional.of(p));

    var out = service.decideVerification(5L, false, "nečitelné doklad");

    assertThat(out).containsEntry("status", SellerTaxProfile.STATUS_REJECTED)
        .containsEntry("verified", false);
    assertThat(p.getVerificationNote()).isEqualTo("nečitelné doklad");
    verify(audit).log(any(), eq("TRADER_VERIFICATION_REJECTED"), eq("user"), eq(5L));
  }

  @Test
  void cannotVerifyNonTrader() {
    when(current.require()).thenReturn(new User());
    User u = trader(5L);
    u.setSellerType("private");
    when(users.findById(5L)).thenReturn(Optional.of(u));

    assertThatThrownBy(() -> service.decideVerification(5L, true, null))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("NOT_A_TRADER"));
  }

  @Test
  void cannotVerifyTraderWithoutDocument() {
    when(current.require()).thenReturn(new User());
    when(users.findById(5L)).thenReturn(Optional.of(trader(5L)));
    SellerTaxProfile p = new SellerTaxProfile();
    p.setUserId(5L);
    when(profiles.findById(5L)).thenReturn(Optional.of(p));
    when(kyc.hasLive(5L)).thenReturn(false);

    assertThatThrownBy(() -> service.decideVerification(5L, true, null))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("NO_DOCUMENT"));
  }

  @Test
  void cannotDecideTwice() {
    when(current.require()).thenReturn(new User());
    when(users.findById(5L)).thenReturn(Optional.of(trader(5L)));
    SellerTaxProfile p = pendingProfile(5L);
    p.applyVerificationStatus(SellerTaxProfile.STATUS_REJECTED);
    when(profiles.findById(5L)).thenReturn(Optional.of(p));

    assertThatThrownBy(() -> service.decideVerification(5L, true, null))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("VERIFICATION_ALREADY_DECIDED"));
  }

  @Test
  void reuploadingDocumentSendsTraderBackToPending() {
    when(current.require()).thenReturn(trader(5L));
    SellerTaxProfile p = new SellerTaxProfile();
    p.setUserId(5L);
    p.applyVerificationStatus(SellerTaxProfile.STATUS_VERIFIED);
    when(profiles.findById(5L)).thenReturn(Optional.of(p));

    service.uploadIdDocument(new MockMultipartFile("file", "doc.png", "image/png",
        new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3}));

    assertThat(p.getVerificationStatus()).isEqualTo(SellerTaxProfile.STATUS_PENDING);
    assertThat(p.isVerified()).isFalse();
    assertThat(p.getVerifiedAt()).isNull();
    assertThat(p.getVerificationNote()).isNull();
  }

  @Test
  void uploadRejectsNonImageMimeType() {
    when(current.require()).thenReturn(trader(5L));
    MockMultipartFile f = new MockMultipartFile("file", "x.exe", "application/x-msdownload", "x".getBytes());

    assertThatThrownBy(() -> service.uploadIdDocument(f))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("INVALID_MIME"));
  }

  @Test
  void uploadRejectsFakeImageWithDeclaredPngType() {
    when(current.require()).thenReturn(trader(5L));
    // deklaruje image/png, ale obsah nemá PNG hlavičku
    MockMultipartFile f = new MockMultipartFile("file", "fake.png", "image/png",
        "toto rozhodne neni png".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> service.uploadIdDocument(f))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("INVALID_MIME"));
  }

  @Test
  void adminCanViewDecryptedDocumentAndItIsAudited() {
    byte[] png = {(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3};
    User admin = new User();
    admin.setId(1L);
    when(current.require()).thenReturn(admin);
    when(users.findById(5L)).thenReturn(Optional.of(trader(5L)));
    SellerTaxProfile p = pendingProfile(5L);
    when(profiles.findById(5L)).thenReturn(Optional.of(p));
    cz.bazar.domain.KycDocument doc = new cz.bazar.domain.KycDocument();
    doc.setId(99L);
    doc.setUserId(5L);
    when(kyc.findLive(5L)).thenReturn(doc);
    when(kyc.readDecrypted(doc)).thenReturn(png);

    byte[] viewed = service.documentForAdmin(5L);

    assertThat(viewed).isEqualTo(png);
    verify(audit).log(eq(1L), eq("TRADER_DOCUMENT_VIEWED"), eq("user"), eq(5L),
        eq("KYC_VERIFICATION"), eq("kyc_document"));
  }

  @Test
  void uploadRejectsEmptyFile() {
    when(current.require()).thenReturn(trader(5L));
    MockMultipartFile f = new MockMultipartFile("file", "x.png", "image/png", new byte[0]);

    assertThatThrownBy(() -> service.uploadIdDocument(f))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("EMPTY_FILE"));
  }

  @Test
  void uploadRejectsFileOverFiveMegabytes() {
    when(current.require()).thenReturn(trader(5L));
    MockMultipartFile f = new MockMultipartFile("file", "big.png", "image/png", new byte[5 * 1024 * 1024 + 1]);

    assertThatThrownBy(() -> service.uploadIdDocument(f))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("FILE_TOO_LARGE"));
  }

  @Test
  void uploadAcceptsPdf() {
    when(current.require()).thenReturn(trader(5L));
    SellerTaxProfile p = new SellerTaxProfile();
    p.setUserId(5L);
    p.setFullName("x".getBytes());
    p.setIban("x".getBytes());
    when(profiles.findById(5L)).thenReturn(Optional.of(p));

    byte[] pdf = "%PDF".getBytes();
    service.uploadIdDocument(new MockMultipartFile("file", "doc.pdf", "application/pdf", pdf));

    verify(kyc).uploadLive(5L, pdf, "application/pdf");
    verify(profiles).save(p);
  }

  @Test
  void verificationStatusOfOwnProfileIsVisible() {
    when(current.require()).thenReturn(trader(5L));
    SellerTaxProfile p = pendingProfile(5L);
    when(profiles.findById(5L)).thenReturn(Optional.of(p));

    var m = service.myVerification();

    assertThat(m).containsEntry("status", SellerTaxProfile.STATUS_PENDING)
        .containsEntry("hasDocument", true);
  }

  // ---------- úplnost daňového profilu (DAC7) ----------

  @Test
  void uploadDoesNotCreatePlaceholderProfile() {
    when(current.require()).thenReturn(trader(5L));
    when(profiles.findById(5L)).thenReturn(Optional.empty());

    service.uploadIdDocument(new MockMultipartFile("file", "doc.png", "image/png",
        new byte[]{(byte) 0x89, 'P', 'N', 'G', 0x0D, 0x0A, 0x1A, 0x0A, 1, 2, 3}));

    org.mockito.ArgumentCaptor<SellerTaxProfile> captor =
        org.mockito.ArgumentCaptor.forClass(SellerTaxProfile.class);
    verify(profiles).save(captor.capture());
    SellerTaxProfile saved = captor.getValue();
    assertThat(saved.getFullName()).isNull();
    assertThat(saved.getDateOfBirth()).isNull();
    assertThat(saved.getStreet()).isNull();
    assertThat(saved.getCity()).isNull();
    assertThat(saved.getPostalCode()).isNull();
    assertThat(saved.getCountry()).isNull();
    assertThat(saved.getIban()).isNull();
  }

  private SellerTaxProfile coreProfile(Long userId, String value) {
    SellerTaxProfile p = new SellerTaxProfile();
    p.setUserId(userId);
    p.setFullName(crypto.encrypt(value));
    p.setDateOfBirth(crypto.encrypt(value));
    p.setStreet(crypto.encrypt(value));
    p.setCity(crypto.encrypt(value));
    p.setPostalCode(crypto.encrypt(value));
    p.setCountry(crypto.encrypt(value));
    p.setIban(crypto.encrypt(value));
    return p;
  }

  private User privateSeller(Long id) {
    User u = trader(id);
    u.setSellerType("private");
    return u;
  }

  private void stubYear(long count, BigDecimal sum) {
    when(listingRepo.aggregateBySellerAndPeriod(any(), any(), any()))
        .thenReturn(java.util.Collections.singletonList(new Object[]{count, sum}));
  }

  @Test
  void publishableRejectsLegacyPlaceholderProfile() {
    User seller = privateSeller(5L);
    SellerTaxProfile p = coreProfile(5L, "—");
    when(profiles.findById(5L)).thenReturn(Optional.of(p));
    stubYear(29, BigDecimal.ZERO);

    assertThatThrownBy(() -> service.requirePublishableForNewListing(seller, BigDecimal.valueOf(100)))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("DAC7_PROFILE_REQUIRED"));
  }

  @Test
  void publishableAcceptsCompleteProfile() {
    User seller = privateSeller(5L);
    SellerTaxProfile p = coreProfile(5L, "Jan Novák");
    when(profiles.findById(5L)).thenReturn(Optional.of(p));
    stubYear(29, BigDecimal.ZERO);

    service.requirePublishableForNewListing(seller, BigDecimal.valueOf(100));
  }

  @Test
  void privateSellerBelowThresholdNeedsNoProfile() {
    User seller = privateSeller(5L);
    stubYear(28, BigDecimal.valueOf(49_900));

    service.requirePublishableForNewListing(seller, BigDecimal.valueOf(99.99));

    verify(profiles, never()).findById(any());
  }

  @Test
  void privateSellerReachingCountThresholdNeedsProfile() {
    User seller = privateSeller(5L);
    stubYear(29, BigDecimal.ZERO);

    assertThatThrownBy(() -> service.requirePublishableForNewListing(seller, BigDecimal.ONE))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("DAC7_PROFILE_REQUIRED"));
  }

  @Test
  void privateSellerReachingAmountThresholdNeedsProfile() {
    User seller = privateSeller(5L);
    stubYear(0, BigDecimal.valueOf(49_900));

    assertThatThrownBy(() -> service.requirePublishableForNewListing(seller, BigDecimal.valueOf(100)))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("DAC7_PROFILE_REQUIRED"));
  }

  @Test
  void priceUpdateReplacesOldPriceAndEnforcesThreshold() {
    User seller = privateSeller(5L);
    stubYear(1, BigDecimal.valueOf(1_000));

    // 1 000 - 1 000 + 50 000 = 50 000 → přesně na prahu
    assertThatThrownBy(() -> service.requirePublishableForListingUpdate(seller,
        BigDecimal.valueOf(1_000), OffsetDateTime.now(), BigDecimal.valueOf(50_000)))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("DAC7_PROFILE_REQUIRED"));
  }

  @Test
  void priceUpdateOfPreviousYearListingCountsAsNewActivity() {
    User seller = privateSeller(5L);
    int year = java.time.LocalDate.now().getYear();
    stubYear(29, BigDecimal.ZERO);

    assertThatThrownBy(() -> service.requirePublishableForListingUpdate(seller,
        BigDecimal.ONE, OffsetDateTime.now().withYear(year - 1), BigDecimal.ONE))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("DAC7_PROFILE_REQUIRED"));
  }

  @Test
  void traderBelowThresholdStillNeedsCompleteProfile() {
    User seller = trader(5L);
    when(profiles.findById(5L)).thenReturn(Optional.empty());

    assertThatThrownBy(() -> service.requirePublishableForNewListing(seller, BigDecimal.ONE))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("DAC7_PROFILE_REQUIRED"));
  }

  @Test
  void saveLocationCreatesProfileWithoutDac7Validation() {
    User u = privateSeller(5L);
    when(current.require()).thenReturn(u);
    when(profiles.findById(5L)).thenReturn(Optional.empty());

    service.saveLocation(new cz.bazar.dto.Dtos.LocationUpdate("Praha", "110 00"));

    org.mockito.ArgumentCaptor<SellerTaxProfile> captor =
        org.mockito.ArgumentCaptor.forClass(SellerTaxProfile.class);
    verify(profiles).save(captor.capture());
    assertThat(captor.getValue().getUserId()).isEqualTo(5L);
    assertThat(captor.getValue().getCity()).isNotNull();
    assertThat(captor.getValue().getPostalCode()).isNotNull();
    assertThat(captor.getValue().getFullName()).isNull();
  }

  @Test
  void saveSellerInfoRejectsIncompleteCoreFields() {
    User u = trader(5L);
    u.setSellerType("private");
    when(current.require()).thenReturn(u);
    when(profiles.findById(5L)).thenReturn(Optional.empty());
    var req = new cz.bazar.dto.Dtos.SellerInfoRequest("private", "Jan Novák", "1990-01-01",
        null, "Praha", "110 00", "CZ", null, null, "CZ6508000000192000145399", null);

    assertThatThrownBy(() -> service.saveSellerInfo(req))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("DAC7_PROFILE_REQUIRED"));
    verify(profiles, never()).save(any());
  }

  @Test
  void saveSellerInfoRejectsInvalidIbanChecksum() {
    User u = trader(5L);
    u.setSellerType("private");
    when(current.require()).thenReturn(u);
    when(profiles.findById(5L)).thenReturn(Optional.empty());
    var req = new cz.bazar.dto.Dtos.SellerInfoRequest("private", "Jan Novák", "1990-05-05",
        "Dlouhá 12", "Praha", "110 00", "CZ", null, null, "CZ6508000000192000145398", null);

    assertThatThrownBy(() -> service.saveSellerInfo(req))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("INVALID_IBAN"));
  }

  @Test
  void saveSellerInfoRejectsInvalidDateOfBirth() {
    User u = trader(5L);
    u.setSellerType("private");
    when(current.require()).thenReturn(u);
    when(profiles.findById(5L)).thenReturn(Optional.empty());
    var req = new cz.bazar.dto.Dtos.SellerInfoRequest("private", "Jan Novák", "neni-datum",
        "Dlouhá 12", "Praha", "110 00", "CZ", null, null, "CZ6508000000192000145399", null);

    assertThatThrownBy(() -> service.saveSellerInfo(req))
        .isInstanceOf(ApiException.class)
        .satisfies(e -> assertThat(((ApiException) e).getCode()).isEqualTo("INVALID_DATE_OF_BIRTH"));
  }

  @Test
  void saveSellerInfoAcceptsCompleteValidProfile() {
    User u = trader(5L);
    u.setSellerType("private");
    when(current.require()).thenReturn(u);
    when(profiles.findById(5L)).thenReturn(Optional.empty());
    var req = new cz.bazar.dto.Dtos.SellerInfoRequest("private", "Jan Novák", "1990-05-05",
        "Dlouhá 12", "Praha", "110 00", "CZ", null, null, "CZ65 0800 0000 1920 0014 5399", null);

    service.saveSellerInfo(req);

    verify(profiles).save(any(SellerTaxProfile.class));
  }

  @Test
  void verificationStatusWithoutProfileIsPending() {
    when(current.require()).thenReturn(trader(5L));
    when(profiles.findById(5L)).thenReturn(Optional.empty());
    when(kyc.hasLive(5L)).thenReturn(false);

    assertThat(service.myVerification()).containsEntry("status", SellerTaxProfile.STATUS_PENDING)
        .containsEntry("hasDocument", false);
  }
}