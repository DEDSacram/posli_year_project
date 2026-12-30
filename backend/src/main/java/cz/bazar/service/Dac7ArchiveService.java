package cz.bazar.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import cz.bazar.crypto.envelope.EnvelopeCryptoService;
import cz.bazar.crypto.envelope.KeyRegistryService;
import cz.bazar.domain.Listing;
import cz.bazar.domain.SaleTransaction;
import cz.bazar.domain.SellerTaxProfile;
import cz.bazar.domain.User;
import cz.bazar.repository.ListingRepository;
import cz.bazar.repository.SaleTransactionRepository;
import cz.bazar.repository.SellerTaxProfileRepository;
import cz.bazar.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * DAC7 archiv: jediný zdroj pravdy pro výkazy. Data jsou šifrovaná ročním
 * cohort klíčem a žijí v separátním schématu archive bez FK na živé uživatele.
 * Archivuje se pouze to, co DAC7 výkaz potřebuje; zbytek lze kdykoli smazat.
 */
@Slf4j
@Service
@RequiredArgsConstructor
public class Dac7ArchiveService {
  private static final DateTimeFormatter TS = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

  private final JdbcTemplate jdbc;
  private final ObjectMapper json;
  private final EnvelopeCryptoService crypto;
  private final KeyRegistryService keys;
  private final UserRepository users;
  private final SellerTaxProfileRepository profiles;
  private final SaleTransactionRepository transactions;
  private final ListingRepository listings;
  private final EmailCryptoService emails;

  @Value("${app.retention.dac7-years:10}")
  private int dac7Years;

  public record SellerPayload(Long userId, String email, String fullName, String dateOfBirth,
                              String street, String city, String postalCode, String country,
                              String taxId, String ico, String iban, String sellerType) {}

  public record SalePayload(Long transactionId, Long sellerId, String sellerEmail, Long listingId,
                            String listingTitle, String priceCzk, String completedAt,
                            String sellerType, String status) {}

  public record SellerRow(Long userId, String email, String fullName, String taxId, String ico,
                          String iban, long salesCount, BigDecimal totalAmountCzk, boolean reportable) {}

  public record SaleLine(Long transactionId, Long sellerId, String sellerEmail, Long listingId,
                         String listingTitle, BigDecimal priceCzk, String completedAt, String sellerType) {}

  public OffsetDateTime retentionUntil(int year) {
    // konec daňového roku + N let (začátek roku year+1+N)
    return LocalDate.of(year + 1, 1, 1).plusYears(dac7Years)
        .atStartOfDay(ZoneId.systemDefault()).toOffsetDateTime();
  }

  /** Archivuje dokončený prodej (voláno ve stejné transakci jako dokončení). */
  @Transactional
  public void archiveSale(SaleTransaction t, Listing listing) {
    if (t == null || t.getCompletedAt() == null) return;
    int year = t.getCompletedAt().atZoneSameInstant(ZoneId.systemDefault()).getYear();
    ensureSellerSnapshot(t.getSellerId(), year);
    String sellerEmail = users.findById(t.getSellerId()).map(emails::decrypt).orElse("");
    SalePayload p = new SalePayload(t.getId(), t.getSellerId(), sellerEmail, t.getListingId(),
        listing == null ? "" : listing.getTitle(), t.getPriceCzk() == null ? "0" : t.getPriceCzk().toPlainString(),
        TS.format(t.getCompletedAt()), t.getSellerTypeSnapshot(), t.getStatus());
    upsertSale(p, year);
  }

  /** Při odstoupení od smlouvy se v archivu jen změní status (DAC7 ho nezapočítá). */
  @Transactional
  public void updateSaleStatus(SaleTransaction t) {
    if (t == null || t.getCompletedAt() == null) return;
    int year = t.getCompletedAt().atZoneSameInstant(ZoneId.systemDefault()).getYear();
    List<Map<String, Object>> rows = jdbc.queryForList(
        "select payload_enc from archive.dac7_sales where transaction_id = ?", t.getId());
    if (rows.isEmpty()) return;
    try {
      byte[] enc = (byte[]) rows.get(0).get("payload_enc");
      SalePayload old = json.readValue(crypto.decrypt(enc), SalePayload.class);
      SalePayload changed = new SalePayload(old.transactionId(), old.sellerId(), old.sellerEmail(),
          old.listingId(), old.listingTitle(), old.priceCzk(), old.completedAt(), old.sellerType(), t.getStatus());
      upsertSale(changed, year);
      ensureSellerSnapshot(t.getSellerId(), year);
    } catch (Exception e) {
      throw new IllegalStateException("Aktualizace DAC7 archivu selhala.", e);
    }
  }

  private void upsertSale(SalePayload payload, int year) {
    try {
      byte[] enc = crypto.encryptForArchive(year, json.writeValueAsString(payload));
      long keyId = EnvelopeCryptoService.keyIdOf(enc);
      jdbc.update("""
          insert into archive.dac7_sales
            (transaction_id, user_id, tax_year, payload_enc, key_id, retention_until)
          values (?, ?, ?, ?, ?, ?)
          on conflict (transaction_id) do update set
            user_id = excluded.user_id, tax_year = excluded.tax_year,
            payload_enc = excluded.payload_enc, key_id = excluded.key_id,
            retention_until = excluded.retention_until
          """, payload.transactionId(), payload.sellerId(), year, enc, keyId, retentionUntil(year));
    } catch (Exception e) {
      throw new IllegalStateException("Zápis DAC7 prodeje do archivu selhal.", e);
    }
  }

  /** Vytvoří/aktualizuje snapshot prodejce pro daný rok (jen dokud je účet aktivní). */
  @Transactional
  public void ensureSellerSnapshot(Long userId, int year) {
    User u = users.findById(userId).orElse(null);
    if (u == null || u.getDeletedAt() != null) return;
    SellerTaxProfile p = profiles.findById(userId).orElse(null);
    SellerPayload payload = new SellerPayload(userId, emails.decrypt(u),
        dec(p == null ? null : p.getFullName()), dec(p == null ? null : p.getDateOfBirth()),
        dec(p == null ? null : p.getStreet()), dec(p == null ? null : p.getCity()),
        dec(p == null ? null : p.getPostalCode()), dec(p == null ? null : p.getCountry()),
        dec(p == null ? null : p.getTaxId()), dec(p == null ? null : p.getIco()),
        dec(p == null ? null : p.getIban()), u.getSellerType());
    try {
      byte[] enc = crypto.encryptForArchive(year, json.writeValueAsString(payload));
      long keyId = EnvelopeCryptoService.keyIdOf(enc);
      jdbc.update("""
          insert into archive.dac7_sellers
            (user_id, tax_year, payload_enc, key_id, retention_until)
          values (?, ?, ?, ?, ?)
          on conflict (user_id, tax_year) do update set
            payload_enc = excluded.payload_enc, key_id = excluded.key_id,
            retention_until = excluded.retention_until, updated_at = now()
          """, userId, year, enc, keyId, retentionUntil(year));
    } catch (Exception e) {
      throw new IllegalStateException("Zápis DAC7 snapshotu prodejce selhal.", e);
    }
  }

  /** Po změně daňového profilu aktualizuj roční snapshoty existujících prodejů. */
  @Transactional
  public void refreshSellerSnapshots(Long userId) {
    List<Integer> years = jdbc.queryForList(
        "select distinct tax_year from archive.dac7_sales where user_id = ? order by tax_year",
        Integer.class, userId);
    for (Integer y : years) ensureSellerSnapshot(userId, y);
  }

  /** Doplnění archivu pro všechny existující dokončené prodeje (idempotentní). */
  @Transactional
  public int backfill() {
    int count = 0;
    List<SaleTransaction> all = transactions.findAll();
    for (SaleTransaction t : all) {
      if ("completed".equals(t.getStatus())) {
        if (t.getCompletedAt() == null) continue;
        Listing l = listings.findById(t.getListingId()).orElse(null);
        archiveSale(t, l);
        count++;
      }
    }
    List<Long> sellers = jdbc.queryForList(
        "select distinct user_id from archive.dac7_sales", Long.class);
    for (Long id : sellers) refreshSellerSnapshots(id);
    return count;
  }

  /** Zajistí, že všechny prodeje uživatele jsou v archivu (voláno před výmazem účtu). */
  @Transactional
  public Integer ensureUserArchived(Long userId) {
    List<SaleTransaction> txs = transactions.findBySellerIdOrderByIdDesc(userId);
    Integer latestYear = null;
    for (SaleTransaction t : txs) {
      if (!"completed".equals(t.getStatus()) || t.getCompletedAt() == null) continue;
      int year = t.getCompletedAt().atZoneSameInstant(ZoneId.systemDefault()).getYear();
      archiveSale(t, listings.findById(t.getListingId()).orElse(null));
      if (latestYear == null || year > latestYear) latestYear = year;
    }
    if (latestYear != null) ensureSellerSnapshot(userId, latestYear);
    return latestYear;
  }

  private String dec(byte[] v) {
    if (v == null || v.length == 0) return "";
    String s = crypto.decrypt(v);
    return s == null ? "" : s;
  }

  @Transactional(readOnly = true)
  public List<SellerRow> collect(int year, boolean includeAll) {
    try {
      Map<Long, SellerPayload> sellerCache = new LinkedHashMap<>();
      Map<Long, long[]> counts = new LinkedHashMap<>();
      Map<Long, BigDecimal> totals = new LinkedHashMap<>();
      List<Map<String, Object>> sales = jdbc.queryForList(
          "select user_id, payload_enc from archive.dac7_sales where tax_year = ?", year);
      for (Map<String, Object> row : sales) {
        long uid = ((Number) row.get("user_id")).longValue();
        SalePayload sp = json.readValue(crypto.decrypt((byte[]) row.get("payload_enc")), SalePayload.class);
        if (!"completed".equals(sp.status())) continue;
        counts.computeIfAbsent(uid, k -> new long[]{0})[0]++;
        totals.merge(uid, new BigDecimal(sp.priceCzk()), BigDecimal::add);
      }
      List<Map<String, Object>> sellers = jdbc.queryForList(
          "select user_id, payload_enc from archive.dac7_sellers where tax_year = ?", year);
      List<SellerRow> out = new ArrayList<>();
      for (Map<String, Object> row : sellers) {
        long uid = ((Number) row.get("user_id")).longValue();
        if (!counts.containsKey(uid)) continue;
        SellerPayload sp = sellerCache.computeIfAbsent(uid, k -> {
          try {
            return json.readValue(crypto.decrypt((byte[]) row.get("payload_enc")), SellerPayload.class);
          } catch (Exception e) {
            throw new IllegalStateException("Čtení DAC7 snapshotu selhalo.", e);
          }
        });
        long count = counts.get(uid)[0];
        BigDecimal total = totals.getOrDefault(uid, BigDecimal.ZERO).setScale(PriceRules.SCALE);
        boolean reportable = count >= SellerService.DAC7_COUNT_THRESHOLD
            || total.compareTo(BigDecimal.valueOf(SellerService.DAC7_AMOUNT_THRESHOLD_CZK)) >= 0;
        if (!includeAll && !reportable) continue;
        out.add(new SellerRow(uid, sp.email(), sp.fullName(), sp.taxId(), sp.ico(), sp.iban(),
            count, total, reportable));
      }
      return out;
    } catch (Exception e) {
      if (e instanceof IllegalStateException ise) throw ise;
      throw new IllegalStateException("Čtení DAC7 archivu selhalo.", e);
    }
  }

  @Transactional(readOnly = true)
  public List<SaleLine> saleLines(int year) {
    try {
      List<SaleLine> out = new ArrayList<>();
      List<Map<String, Object>> rows = jdbc.queryForList(
          "select payload_enc from archive.dac7_sales where tax_year = ? order by transaction_id", year);
      for (Map<String, Object> row : rows) {
        SalePayload sp = json.readValue(crypto.decrypt((byte[]) row.get("payload_enc")), SalePayload.class);
        if (!"completed".equals(sp.status())) continue;
        BigDecimal price = sp.priceCzk() == null ? BigDecimal.ZERO
            : new BigDecimal(sp.priceCzk()).setScale(PriceRules.SCALE);
        out.add(new SaleLine(sp.transactionId(), sp.sellerId(), sp.sellerEmail(), sp.listingId(),
            sp.listingTitle(), price, sp.completedAt(), sp.sellerType()));
      }
      return out;
    } catch (Exception e) {
      throw new IllegalStateException("Čtení DAC7 prodejů z archivu selhalo.", e);
    }
  }

  /**
   * Smaže archivní řádky po uplynutí retence, zničí cohort klíče, na které už
   * nic neodkazuje, a vrátí počet smazaných řádků.
   */
  @Transactional
  public int expireArchive(OffsetDateTime now) {
    int deleted = jdbc.update("delete from archive.dac7_sales where retention_until <= ?", now);
    deleted += jdbc.update("delete from archive.dac7_sellers where retention_until <= ?", now);
    destroyUnreferencedArchiveKeys();
    return deleted;
  }

  @Transactional
  public int destroyUnreferencedArchiveKeys() {
    int destroyed = 0;
    for (Integer year : jdbc.queryForList(
        "select distinct cast(cohort as integer) from data_encryption_keys "
            + "where domain = 'dac7_archive' and status in ('active','retired') order by 1", Integer.class)) {
      List<Long> keyIds = jdbc.queryForList(
          "select id from data_encryption_keys where domain='dac7_archive' and cohort=? and status in ('active','retired')",
          Long.class, String.valueOf(year));
      for (Long keyId : keyIds) {
        Integer refs = jdbc.queryForObject("""
            select (select count(*) from archive.dac7_sales where key_id = ?)
                 + (select count(*) from archive.dac7_sellers where key_id = ?)
                 + (select count(*) from public.kyc_documents where key_id = ? and status = 'archived')
            """, Integer.class, keyId, keyId, keyId);
        if (refs == null || refs == 0) {
          keys.destroyKey(keyId);
          destroyed++;
        }
      }
    }
    return destroyed;
  }
}
