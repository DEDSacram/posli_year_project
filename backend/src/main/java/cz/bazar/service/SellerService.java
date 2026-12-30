package cz.bazar.service;

import cz.bazar.crypto.envelope.EnvelopeCryptoService;
import cz.bazar.domain.KycDocument;
import cz.bazar.domain.SellerTaxProfile;
import cz.bazar.domain.User;
import cz.bazar.dto.Dtos.*;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.ListingRepository;
import cz.bazar.repository.SaleTransactionRepository;
import cz.bazar.repository.SellerTaxProfileRepository;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.SignedUrlService;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.multipart.MultipartFile;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

@Service
@RequiredArgsConstructor
public class SellerService {
  /** 2000 EUR ~ 50 000 CZK (orientacni kurz 25 CZK/EUR dle navrhu projektu, viz README.md). */
  public static final long DAC7_AMOUNT_THRESHOLD_CZK = 50_000L;
  public static final long DAC7_COUNT_THRESHOLD = 30L;

  private final SellerTaxProfileRepository profiles;
  private final UserRepository users;
  private final SaleTransactionRepository transactions;
  private final ListingRepository listingRepo;
  private final EnvelopeCryptoService crypto;
  private final CurrentUserService current;
  private final AuditService audit;
  private final KycService kyc;
  private final Dac7ArchiveService dac7Archive;
  private final SignedUrlService signedUrls;

  @org.springframework.beans.factory.annotation.Value("${app.files.public-base:/api}")
  private String filesPublicBase;

  @Transactional
  public void saveSellerInfo(SellerInfoRequest r) {
    User me = current.require();
    if (r.sellerType() != null && !Set.of("private", "trader").contains(r.sellerType())) {
      throw ApiException.badRequest("INVALID_SELLER_TYPE", "Neplatný typ prodejce.");
    }
    if (r.iban() != null && !r.iban().isBlank() && !isValidIban(r.iban())) {
      throw ApiException.badRequest("INVALID_IBAN", "IBAN není platný (formát nebo kontrolní součet).");
    }
    if (r.dateOfBirth() != null && !r.dateOfBirth().isBlank() && !isValidDateOfBirth(r.dateOfBirth())) {
      throw ApiException.badRequest("INVALID_DATE_OF_BIRTH", "Datum narození není platné.");
    }
    String newType = r.sellerType() != null ? r.sellerType() : me.getSellerType();
    me.setSellerType(newType);
    users.save(me);

    SellerTaxProfile p = profiles.findById(me.getId()).orElseGet(() -> {
      SellerTaxProfile np = new SellerTaxProfile();
      np.setUserId(me.getId());
      return np;
    });
    if (r.fullName() != null) p.setFullName(crypto.encrypt(r.fullName()));
    if (r.dateOfBirth() != null) p.setDateOfBirth(crypto.encrypt(r.dateOfBirth()));
    if (r.street() != null) p.setStreet(crypto.encrypt(r.street()));
    if (r.city() != null) p.setCity(crypto.encrypt(r.city()));
    if (r.postalCode() != null) p.setPostalCode(crypto.encrypt(r.postalCode()));
    if (r.country() != null) p.setCountry(crypto.encrypt(r.country()));
    if (r.taxId() != null) p.setTaxId(crypto.encrypt(r.taxId()));
    if (r.ico() != null) p.setIco(crypto.encrypt(r.ico()));
    if (r.iban() != null) p.setIban(crypto.encrypt(r.iban()));
    if (r.selfCertification() != null) p.setSelfCert(r.selfCertification());
    p.setUpdatedAt(OffsetDateTime.now());

    validateForType(newType, p, me.getId());
    profiles.save(p);
    dac7Archive.refreshSellerSnapshots(me.getId());
  }

  private void validateForType(String type, SellerTaxProfile p, Long userId) {
    boolean hasIco = hasRealText(p.getIco());
    boolean hasDoc = kyc.hasLive(userId);
    if ("trader".equals(type)) {
      if (!hasIco || !hasDoc || !p.isSelfCert()) {
        throw ApiException.unprocessable("TRADER_PROFILE_INCOMPLETE",
            "Obchodník musí mít IČO, kopii dokladu a čestné prohlášení.");
      }
    }
    if (!hasCompleteCoreFields(p)) {
      throw ApiException.unprocessable("DAC7_PROFILE_REQUIRED",
          "Doplňte daňový profil (jméno, datum narození, adresa, IBAN).");
    }
  }

  /** Všechna povinná DAC7 pole vyplněná neprázdnou reálnou hodnotou. */
  private boolean hasCompleteCoreFields(SellerTaxProfile p) {
    return hasRealText(p.getFullName()) && hasRealText(p.getDateOfBirth())
        && hasRealText(p.getStreet()) && hasRealText(p.getCity())
        && hasRealText(p.getPostalCode()) && hasRealText(p.getCountry())
        && hasRealText(p.getIban());
  }

  /** Legacy placeholder "—" (z nahrávání dokladu před profilem) se počítá jako chybějící. */
  private boolean hasRealText(byte[] encrypted) {
    if (encrypted == null || encrypted.length == 0) return false;
    String v = crypto.decrypt(encrypted);
    return v != null && !v.isBlank() && !"—".equals(v.trim());
  }

  @Transactional
  public void uploadIdDocument(MultipartFile file) {
    User me = current.require();
    if (file == null || file.isEmpty()) throw ApiException.badRequest("EMPTY_FILE", "Soubor je prázdný.");
    if (file.getSize() > 5 * 1024 * 1024) throw ApiException.badRequest("FILE_TOO_LARGE", "Soubor je větší než 5 MB.");
    String ct = file.getContentType() == null ? "" : file.getContentType();
    if (!ct.startsWith("image/") && !ct.equals("application/pdf")) {
      throw ApiException.badRequest("INVALID_MIME", "Povolen je pouze obrázek nebo PDF.");
    }
    byte[] raw;
    try {
      raw = file.getBytes();
    } catch (Exception e) {
      throw ApiException.badRequest("UPLOAD_FAILED", "Nahrání dokladu selhalo.");
    }
    // Obsah ověřujeme podle magických hlaviček, ne podle klientem deklarovaného
    // Content-Type (ten lze libovolně nastavit).
    if (sniffDocumentMime(raw) == null) {
      throw ApiException.badRequest("INVALID_MIME",
          "Obsah souboru neodpovídá obrázku ani PDF — doklad nebyl nahrán.");
    }
    try {
      SellerTaxProfile p = profiles.findById(me.getId()).orElseGet(() -> {
        SellerTaxProfile np = new SellerTaxProfile();
        np.setUserId(me.getId());
        return np;
      });
      // Profil může vzniknout jen s dokladem (daňové údaje se doplní přes seller-info).
      // Žádné placeholdery: "vyplněné" pole nesmí projít validací ani do DAC7 výkazu.
      // DOKLAD TOTOŽNOSTI SE ULOŽÍ ZŠIFROVANĚ (dřív plaintext — chyba; GDPR/DAC7).
      // Nový doklad vždy znovu putuje k ověření administrátorem (DSA).
      p.applyVerificationStatus(SellerTaxProfile.STATUS_PENDING);
      p.setVerificationNote(null);
      p.setVerifiedAt(null);
      p.setVerifiedBy(null);
      p.setUpdatedAt(OffsetDateTime.now());
      profiles.save(p);
      // Samotný obsah jde do šifrovaného objektového úložiště, nikdy do DB.
      kyc.uploadLive(me.getId(), raw, sniffDocumentMime(raw));
    } catch (ApiException e) { throw e; }
    catch (Exception e) { throw ApiException.badRequest("UPLOAD_FAILED", "Nahrání dokladu selhalo."); }
  }

  /** MIME dokladu podle magické hlavičky obsahu; null = nerozpoznaný formát. */
  public static String sniffDocumentMime(byte[] b) {
    if (b == null || b.length < 4) return null;
    if (b[0] == (byte) 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G') return "image/png";
    if (b[0] == (byte) 0xFF && b[1] == (byte) 0xD8 && b[2] == (byte) 0xFF) return "image/jpeg";
    if (b[0] == 'G' && b[1] == 'I' && b[2] == 'F' && b[3] == '8') return "image/gif";
    if (b[0] == '%' && b[1] == 'P' && b[2] == 'D' && b[3] == 'F') return "application/pdf";
    return null;
  }


  /** Vydá krátkodobě podepsané URL pro stažení KYC dokumentu (COMPLIANCE, auditováno). */
  @Transactional
  public Map<String, Object> documentSignedUrl(Long userId) {
    User admin = current.require();
    User target = users.findById(userId)
        .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "Uživatel nenalezen."));
    if (!"trader".equals(target.getSellerType()))
      throw ApiException.badRequest("NOT_A_TRADER", "Uživatel není obchodník.");
    KycDocument doc = kyc.requireForAdmin(userId);
    String token = signedUrls.create(doc.getId(), admin.getId(), java.time.Duration.ofMinutes(5));
    audit.log(admin.getId(), "KYC_URL_ISSUED", "user", userId, "KYC_VERIFICATION", "kyc_document");
    return Map.of("url", filesPublicBase + "/files/kyc?token=" + token, "expiresInSeconds", 300);
  }

  /**
   * Dešifrovaný doklad pro administrátora, který o ověření rozhoduje.
   * Každé zobrazení se audit­uje. Selhání dešifrace hlásíme, nikdy nehádáme.
   */
  @Transactional
  public byte[] documentForAdmin(Long userId) {
    User admin = current.require();
    User target = users.findById(userId)
        .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "Uživatel nenalezen."));
    if (!"trader".equals(target.getSellerType()))
      throw ApiException.badRequest("NOT_A_TRADER", "Uživatel není obchodník.");
    profiles.findById(userId).orElseThrow(() ->
        ApiException.unprocessable("NO_DOCUMENT", "Obchodník nemá nahrán žádný doklad."));
    KycDocument doc = kyc.findLive(userId);
    if (doc == null) {
      throw ApiException.unprocessable("NO_DOCUMENT", "Obchodník nemá nahrán žádný doklad.");
    }
    byte[] plain;
    try {
      plain = kyc.readDecrypted(doc);
    } catch (RuntimeException e) {
      throw ApiException.unprocessable("DOCUMENT_UNREADABLE", "Doklad se nepodařilo dešifrovat.");
    }
    audit.log(admin.getId(), "TRADER_DOCUMENT_VIEWED", "user", userId, "KYC_VERIFICATION", "kyc_document");
    return plain;
  }

  public Dac7Status dac7Status() {
    User me = current.require();
    int year = LocalDate.now().getYear();
    long count = transactions.countCompletedBySellerAndYear(me.getId(), year);
    BigDecimal total = transactions.sumCompletedBySellerAndYear(me.getId(), year);
    if (total == null) total = BigDecimal.ZERO;
    boolean reportable = count >= DAC7_COUNT_THRESHOLD
        || total.compareTo(BigDecimal.valueOf(DAC7_AMOUNT_THRESHOLD_CZK)) >= 0;
    return new Dac7Status(count, total, reportable);
  }

  /** Vlastní daňový profil pro předvyplnění formuláře účtu (dešifrovaný jen vlastníkovi). */
  public Map<String, Object> mySellerInfo() {
    User me = current.require();
    audit.log(me.getId(), "SELLER_PROFILE_READ", "user", me.getId(), "OWN_PROFILE", "tax_profile");
    SellerTaxProfile p = profiles.findById(me.getId()).orElse(null);
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("sellerType", me.getSellerType());
    m.put("hasProfile", p != null);
    m.put("fullName", p == null ? null : crypto.decrypt(p.getFullName()));
    m.put("dateOfBirth", p == null ? null : crypto.decrypt(p.getDateOfBirth()));
    m.put("street", p == null ? null : crypto.decrypt(p.getStreet()));
    m.put("city", p == null ? null : crypto.decrypt(p.getCity()));
    m.put("postalCode", p == null ? null : crypto.decrypt(p.getPostalCode()));
    m.put("country", p == null ? null : crypto.decrypt(p.getCountry()));
    m.put("taxId", p == null ? null : crypto.decrypt(p.getTaxId()));
    m.put("ico", p == null ? null : crypto.decrypt(p.getIco()));
    m.put("iban", p == null ? null : crypto.decrypt(p.getIban()));
    m.put("selfCertification", p != null && p.isSelfCert());
    m.put("hasIdDocument", kyc.hasLive(me.getId()));
    return m;
  }

  /** Poloha z daňového profilu pro předvyplnění inzerátu (jen vlastní údaje). */
  public Map<String, Object> myLocation() {
    User me = current.require();
    audit.log(me.getId(), "SELLER_LOCATION_READ", "user", me.getId(), "OWN_PROFILE", "city,postalCode,country");
    SellerTaxProfile p = profiles.findById(me.getId()).orElse(null);
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("hasProfile", p != null && p.getCity() != null);
    m.put("city", p == null ? null : crypto.decrypt(p.getCity()));
    m.put("postalCode", p == null ? null : crypto.decrypt(p.getPostalCode()));
    m.put("country", p == null ? null : crypto.decrypt(p.getCountry()));
    return m;
  }

  /** Uložení polohy z inzerátu do profilu (jen město + PSČ, bez validace celého DAC7). */
  @Transactional
  public Map<String, Object> saveLocation(LocationUpdate r) {
    User me = current.require();
    String city = r.city() == null ? "" : r.city().strip();
    String zip = r.postalCode() == null ? "" : r.postalCode().replaceAll("\\s", "");
    if (city.length() < 2) {
      throw ApiException.badRequest("INVALID_CITY", "Zadejte město.");
    }
    if (!zip.matches("\\d{3,10}")) {
      throw ApiException.badRequest("INVALID_ZIP", "PSČ má obsahovat číslice (např. 110 00).");
    }
    // Profil smí vzniknout i před vyplněním DAC7 údajů (poloha se ukládá i prodejcům
    // pod prahem, kteří daňový profil zatím nepotřebují).
    SellerTaxProfile p = profiles.findById(me.getId()).orElseGet(() -> {
      SellerTaxProfile np = new SellerTaxProfile();
      np.setUserId(me.getId());
      return np;
    });
    p.setCity(crypto.encrypt(city));
    p.setPostalCode(crypto.encrypt(zip));
    p.setUpdatedAt(OffsetDateTime.now());
    profiles.save(p);
    return myLocation();
  }

  /**
   * DAC7 gate při vytvoření inzerátu. Bez plateb nelze spolehlivě zjistit dokončené
   * prodeje, proto se práh počítá z inzerátů vytvořených v aktuálním roce (včetně
   * smazaných — soft-delete nesmí počítadlo resetovat) a z nově vkládaného inzerátu.
   */
  public void requirePublishableForNewListing(User seller, BigDecimal price) {
    users.findByIdForUpdate(seller.getId());
    YearStats base = yearStats(seller.getId(), LocalDate.now().getYear());
    requirePublishableIfThreshold(seller,
        reachedThreshold(base.count() + 1, base.sum().add(price)));
  }

  /**
   * Stejný gate při úpravě ceny existujícího inzerátu. Jinak by šlo vložit levný
   * inzerát bez profilu a cenu zvýšit dodatečně nad práh.
   */
  public void requirePublishableForListingUpdate(User seller, BigDecimal oldPrice,
                                                 OffsetDateTime listingCreatedAt, BigDecimal newPrice) {
    users.findByIdForUpdate(seller.getId());
    int year = LocalDate.now().getYear();
    YearStats base = yearStats(seller.getId(), year);
    long count = base.count();
    BigDecimal sum = base.sum();
    boolean sameYear = listingCreatedAt != null && listingCreatedAt.getYear() == year;
    if (sameYear) {
      // Inzerát už je v ročním součtu zahrnutý — nahradit starou cenu novou.
      sum = sum.subtract(nz(oldPrice));
    } else {
      // Inzerát z předchozího roku se po úpravě může stát letošní aktivitou.
      count += 1;
    }
    sum = sum.add(newPrice);
    requirePublishableIfThreshold(seller, reachedThreshold(count, sum));
  }

  private record YearStats(long count, BigDecimal sum) {}

  /** Agregace inzerátů prodejce za kalendářní rok jedním dotazem (rozsah = index-friendly). */
  private YearStats yearStats(Long sellerId, int year) {
    OffsetDateTime from = LocalDate.of(year, 1, 1).atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime();
    List<Object[]> rows = listingRepo.aggregateBySellerAndPeriod(sellerId, from, from.plusYears(1));
    if (rows == null || rows.isEmpty() || rows.get(0) == null) return new YearStats(0, BigDecimal.ZERO);
    Object[] r = rows.get(0);
    long count = r[0] == null ? 0 : ((Number) r[0]).longValue();
    BigDecimal sum = nz((BigDecimal) r[1]);
    return new YearStats(count, sum);
  }

  private static boolean reachedThreshold(long count, BigDecimal sum) {
    return count >= DAC7_COUNT_THRESHOLD
        || sum.compareTo(BigDecimal.valueOf(DAC7_AMOUNT_THRESHOLD_CZK)) >= 0;
  }

  private static BigDecimal nz(BigDecimal v) {
    return v == null ? BigDecimal.ZERO : v;
  }

  /**
   * Obchodník (DSA) musí mít kompletní profil vždy; soukromý prodejce jen při
   * překročení DAC7 prahu. Pod prahem se profil nevyžaduje.
   */
  private void requirePublishableIfThreshold(User seller, boolean thresholdReached) {
    boolean trader = "trader".equals(seller.getSellerType());
    if (!trader && !thresholdReached) return;
    SellerTaxProfile p = profiles.findById(seller.getId()).orElse(null);
    if (p == null || !hasCompleteCoreFields(p)) {
      throw ApiException.unprocessable("DAC7_PROFILE_REQUIRED",
          "Pro publikaci doplňte daňový profil (jméno, datum narození, adresa, IBAN).");
    }
    if (trader) {
      boolean hasDoc = kyc.hasLive(seller.getId());
      if (!hasRealText(p.getIco()) || !hasDoc || !p.isSelfCert()) {
        throw ApiException.unprocessable("DAC7_PROFILE_REQUIRED",
            "Obchodník musí mít IČO, doklad totožnosti a čestné prohlášení.");
      }
    }
  }

  // ---------- Ověřování obchodníků (DSA) ----------

  /** Stav ověření vlastního profilu — vidí ho prodejce, ne daňové údaje. */
  public Map<String, Object> myVerification() {
    User me = current.require();
    SellerTaxProfile p = profiles.findById(me.getId()).orElse(null);
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("status", p == null ? SellerTaxProfile.STATUS_PENDING : p.getVerificationStatus());
    m.put("hasDocument", kyc.hasLive(me.getId()));
    m.put("verifiedAt", p == null ? null : p.getVerifiedAt());
    m.put("note", p == null ? null : p.getVerificationNote());
    return m;
  }

  /** Obchodníci s nahráným dokladem, kteří čekají na rozhodnutí administrátora. */
  @Transactional(readOnly = true)
  public List<Map<String, Object>> pendingVerifications() {
    List<Map<String, Object>> out = new java.util.ArrayList<>();
    for (SellerTaxProfile p : profiles.findPendingTraderVerifications()) {
      Map<String, Object> m = new LinkedHashMap<>();
      m.put("userId", p.getUserId());
      m.put("status", p.getVerificationStatus());
      m.put("hasIco", hasText(p.getIco()));
      m.put("selfCert", p.isSelfCert());
      m.put("submittedAt", p.getUpdatedAt());
      m.put("verified", p.isVerified());
      users.findById(p.getUserId()).ifPresent(u -> m.put("displayName", u.getDisplayName()));
      out.add(m);
    }
    return out;
  }

  /**
   * Rozhodnutí administrátora o dokladu obchodníka. Po schválení zůstává doklad
   * platný i pro budoucí profilové změny; zamítnutí lze zdůvodnit v poznámce.
   */
  @Transactional
  public Map<String, Object> decideVerification(Long userId, boolean approve, String note) {
    User admin = current.require();
    User target = users.findById(userId)
        .orElseThrow(() -> ApiException.notFound("USER_NOT_FOUND", "Uživatel nenalezen."));
    if (!"trader".equals(target.getSellerType()))
      throw ApiException.badRequest("NOT_A_TRADER", "Uživatel není obchodník.");
    SellerTaxProfile p = profiles.findById(userId).orElseThrow(() ->
        ApiException.unprocessable("NO_DOCUMENT", "Obchodník nemá nahrán žádný doklad k ověření."));
    if (!kyc.hasLive(userId))
      throw ApiException.unprocessable("NO_DOCUMENT", "Obchodník nemá nahrán žádný doklad k ověření.");
    // Rozhodnutí lze vydat jen nad dokladem, který dosud nikdo neposoudil.
    if (!SellerTaxProfile.STATUS_PENDING.equals(p.getVerificationStatus()))
      throw ApiException.conflict("VERIFICATION_ALREADY_DECIDED",
          "O tomto dokladu už bylo rozhodnuto. Prodejce musí nahrát doklad znovu.");
    p.applyVerificationStatus(approve
        ? SellerTaxProfile.STATUS_VERIFIED : SellerTaxProfile.STATUS_REJECTED);
    p.setVerificationNote(note);
    p.setVerifiedAt(OffsetDateTime.now());
    p.setVerifiedBy(admin.getId());
    p.setUpdatedAt(OffsetDateTime.now());
    profiles.save(p);
    audit.log(admin.getId(), approve ? "TRADER_VERIFICATION_APPROVED" : "TRADER_VERIFICATION_REJECTED",
        "user", userId);
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("userId", userId);
    m.put("status", p.getVerificationStatus());
    m.put("verified", p.isVerified());
    m.put("note", p.getVerificationNote());
    m.put("verifiedAt", p.getVerifiedAt());
    return m;
  }

  private boolean hasText(byte[] encrypted) {
    return hasRealText(encrypted);
  }

  /** IBAN: formát + kontrolní součet mod-97 (stejné pravidlo jako web/Android klienti). */
  static boolean isValidIban(String raw) {
    String iban = raw.replaceAll("\\s", "").toUpperCase(java.util.Locale.ROOT);
    if (!iban.matches("[A-Z]{2}[0-9]{2}[A-Z0-9]{11,30}")) return false;
    String rearranged = iban.substring(4) + iban.substring(0, 4);
    int remainder = 0;
    for (int i = 0; i < rearranged.length(); i++) {
      char c = rearranged.charAt(i);
      String digits = Character.isDigit(c) ? String.valueOf(c) : String.valueOf(c - 'A' + 10);
      for (int j = 0; j < digits.length(); j++) {
        remainder = (remainder * 10 + (digits.charAt(j) - '0')) % 97;
      }
    }
    return remainder == 1;
  }

  /** Datum narození: ISO datum a věk alespoň 15 let (jako webová validace). */
  static boolean isValidDateOfBirth(String raw) {
    try {
      java.time.LocalDate dob = java.time.LocalDate.parse(raw.trim());
      return !dob.isAfter(java.time.LocalDate.now().minusYears(15));
    } catch (Exception e) {
      return false;
    }
  }
}
