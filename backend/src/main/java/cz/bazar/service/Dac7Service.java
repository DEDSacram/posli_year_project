package cz.bazar.service;

import cz.bazar.crypto.envelope.EnvelopeCryptoService;
import cz.bazar.domain.Listing;
import cz.bazar.domain.SaleTransaction;
import cz.bazar.domain.SellerTaxProfile;
import cz.bazar.domain.User;
import cz.bazar.repository.ListingRepository;
import cz.bazar.repository.SaleTransactionRepository;
import cz.bazar.repository.SellerTaxProfileRepository;
import cz.bazar.repository.UserRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.time.format.DateTimeFormatter;
import java.util.*;

/**
 * Daňový výkaz pro platformu (DAC7 — směrnice 2011/16/EU, implementovaná v ČR
 * zákonným opatřením a vyhláškou k DZ). Výkaz obsahuje za každého prodejce
 * identifikační údaje (jméno, DIČ/IČO), počet a hodnotu prodejů a příznak,
 * zda prodejce překročil reportingový práh.
 */
@Service
@RequiredArgsConstructor
public class Dac7Service {
  private static final DateTimeFormatter TS = DateTimeFormatter.ISO_OFFSET_DATE_TIME;

  private final SaleTransactionRepository transactions;
  private final UserRepository users;
  private final SellerTaxProfileRepository profiles;
  private final ListingRepository listings;
  private final EnvelopeCryptoService crypto;

  /** Řádek výkazu — jedna obchodující osoba. */
  public record Row(Long userId, String email, String fullName, String taxId, String ico,
                    String iban, long salesCount, BigDecimal totalAmountCzk, boolean reportable) {}

  /** Detail jednoho prodeje pro rozšířený výkaz (`?detail=true`). */
  public record SaleLine(Long transactionId, Long sellerId, String sellerEmail, Long listingId,
                         String listingTitle, BigDecimal priceCzk, String completedAt, String sellerType) {}

  public List<Row> collect(int year) {
    List<Object[]> agg = transactions.aggregateBySellerAndYear(year);
    List<Row> out = new ArrayList<>();
    for (Object[] a : agg) {
      Long sellerId = ((Number) a[0]).longValue();
      long count = ((Number) a[1]).longValue();
      BigDecimal total = amount(a[2]);
      boolean reportable = count >= SellerService.DAC7_COUNT_THRESHOLD
          || total.compareTo(BigDecimal.valueOf(SellerService.DAC7_AMOUNT_THRESHOLD_CZK)) >= 0;
      if (!reportable) continue; // jen prodejci nad prahem
      out.add(rowFor(sellerId, count, total, true));
    }
    return out;
  }

  /** Všichni prodejci daného roku včetně těch pod prahem (pro kontrolní souhrn). */
  public List<Row> collectAll(int year) {
    List<Object[]> agg = transactions.aggregateBySellerAndYear(year);
    List<Row> out = new ArrayList<>();
    for (Object[] a : agg) {
      Long sellerId = ((Number) a[0]).longValue();
      long count = ((Number) a[1]).longValue();
      BigDecimal total = amount(a[2]);
      boolean reportable = count >= SellerService.DAC7_COUNT_THRESHOLD
          || total.compareTo(BigDecimal.valueOf(SellerService.DAC7_AMOUNT_THRESHOLD_CZK)) >= 0;
      out.add(rowFor(sellerId, count, total, reportable));
    }
    return out;
  }

  private static BigDecimal amount(Object value) {
    if (value == null) return BigDecimal.ZERO.setScale(PriceRules.SCALE);
    BigDecimal b = value instanceof BigDecimal v ? v : new BigDecimal(value.toString());
    return b.setScale(PriceRules.SCALE);
  }

  private Row rowFor(Long sellerId, long count, BigDecimal total, boolean reportable) {
    User u = users.findById(sellerId).orElse(null);
    String email = u == null ? "" : u.getEmail();
    String name = "", taxId = "", ico = "", iban = "";
    SellerTaxProfile p = profiles.findById(sellerId).orElse(null);
    if (p != null) {
      name = dec(p.getFullName());
      taxId = dec(p.getTaxId());
      ico = dec(p.getIco());
      iban = dec(p.getIban());
    }
    return new Row(sellerId, email, name, taxId, ico, iban, count, total, reportable);
  }

  /** Rozšířený výkaz: agregace po prodejcích i jednotlivé prodeje. */
  @Transactional(readOnly = true)
  public List<SaleLine> saleLines(int year) {
    List<SaleLine> out = new ArrayList<>();
    for (SaleTransaction t : transactions.findAllCompletedByYear(year)) {
      String email = users.findById(t.getSellerId()).map(User::getEmail).orElse("");
      String title = listings.findById(t.getListingId()).map(Listing::getTitle).orElse("");
      out.add(new SaleLine(t.getId(), t.getSellerId(), email, t.getListingId(), title,
          t.getPriceCzk() == null ? null : t.getPriceCzk().setScale(PriceRules.SCALE),
          t.getCompletedAt() == null ? null : TS.format(t.getCompletedAt()),
          t.getSellerTypeSnapshot()));
    }
    return out;
  }

  /** Souhrn pro dashboard administrace (JSON, bez exportu do souboru). */
  @Transactional(readOnly = true)
  public Map<String, Object> summary(int year) {
    List<Row> all = collectAll(year);
    long reportable = all.stream().filter(Row::reportable).count();
    long totalSales = all.stream().mapToLong(Row::salesCount).sum();
    BigDecimal totalAmount = all.stream().map(Row::totalAmountCzk)
        .reduce(BigDecimal.ZERO, BigDecimal::add).setScale(PriceRules.SCALE);
    Map<String, Object> m = new LinkedHashMap<>();
    m.put("year", year);
    m.put("sellerCount", all.size());
    m.put("reportableSellerCount", reportable);
    m.put("totalSales", totalSales);
    m.put("totalAmountCzk", totalAmount);
    m.put("countThreshold", SellerService.DAC7_COUNT_THRESHOLD);
    m.put("amountThresholdCzk", SellerService.DAC7_AMOUNT_THRESHOLD_CZK);
    m.put("sellers", all);
    return m;
  }

  public String exportCsv(int year) {
    java.io.StringWriter w = new java.io.StringWriter();
    try { writeCsv(year, w); } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    return w.toString();
  }

  /** Streamující zápis CSV — výkaz se neskládá celý v paměti. */
  public void writeCsv(int year, Appendable out) throws java.io.IOException {
    out.append("user_id;email;full_name;tax_id;ico;iban;sales_count;total_amount_czk;reportable\n");
    for (Row r : collect(year)) {
      out.append(String.valueOf(r.userId())).append(';').append(esc(r.email())).append(';')
        .append(esc(r.fullName())).append(';').append(esc(r.taxId())).append(';')
        .append(esc(r.ico())).append(';').append(esc(r.iban())).append(';')
        .append(String.valueOf(r.salesCount())).append(';').append(PriceRules.format(r.totalAmountCzk())).append(';')
        .append(String.valueOf(r.reportable())).append('\n');
    }
  }

  public String exportSalesCsv(int year) {
    java.io.StringWriter w = new java.io.StringWriter();
    try { writeSalesCsv(year, w); } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    return w.toString();
  }

  public void writeSalesCsv(int year, Appendable out) throws java.io.IOException {
    out.append("transaction_id;seller_id;seller_email;listing_id;price_czk;completed_at;seller_type\n");
    for (SaleLine s : saleLines(year)) {
      out.append(String.valueOf(s.transactionId())).append(';').append(String.valueOf(s.sellerId())).append(';')
        .append(esc(s.sellerEmail())).append(';').append(String.valueOf(s.listingId())).append(';')
        .append(PriceRules.format(s.priceCzk())).append(';').append(esc(s.completedAt())).append(';')
        .append(esc(s.sellerType())).append('\n');
    }
  }

  public String exportXml(int year) {
    java.io.StringWriter w = new java.io.StringWriter();
    try { writeXml(year, w); } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    return w.toString();
  }

  public void writeXml(int year, Appendable out) throws java.io.IOException {
    out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<dac7 year=\"").append(String.valueOf(year)).append("\">\n");
    for (Row r : collect(year)) {
      out.append("  <seller id=\"").append(String.valueOf(r.userId())).append("\">\n")
        .append("    <email>").append(xml(r.email())).append("</email>\n")
        .append("    <fullName>").append(xml(r.fullName())).append("</fullName>\n")
        .append("    <taxId>").append(xml(r.taxId())).append("</taxId>\n")
        .append("    <ico>").append(xml(r.ico())).append("</ico>\n")
        .append("    <salesCount>").append(String.valueOf(r.salesCount())).append("</salesCount>\n")
        .append("    <totalAmountCzk>").append(PriceRules.format(r.totalAmountCzk())).append("</totalAmountCzk>\n")
        .append("    <reportable>").append(String.valueOf(r.reportable())).append("</reportable>\n")
        .append("  </seller>\n");
    }
    out.append("</dac7>\n");
  }

  public String exportSalesXml(int year) {
    java.io.StringWriter w = new java.io.StringWriter();
    try { writeSalesXml(year, w); } catch (java.io.IOException e) { throw new IllegalStateException(e); }
    return w.toString();
  }

  public void writeSalesXml(int year, Appendable out) throws java.io.IOException {
    out.append("<?xml version=\"1.0\" encoding=\"UTF-8\"?>\n<dac7-sales year=\"").append(String.valueOf(year)).append("\">\n");
    for (SaleLine s : saleLines(year)) {
      out.append("  <sale id=\"").append(String.valueOf(s.transactionId())).append("\">\n")
        .append("    <sellerId>").append(String.valueOf(s.sellerId())).append("</sellerId>\n")
        .append("    <sellerEmail>").append(xml(s.sellerEmail())).append("</sellerEmail>\n")
        .append("    <listingId>").append(String.valueOf(s.listingId())).append("</listingId>\n")
        .append("    <priceCzk>").append(PriceRules.format(s.priceCzk())).append("</priceCzk>\n")
        .append("    <completedAt>").append(xml(s.completedAt())).append("</completedAt>\n")
        .append("    <sellerType>").append(xml(s.sellerType())).append("</sellerType>\n")
        .append("  </sale>\n");
    }
    out.append("</dac7-sales>\n");
  }

  /**
   * Dešifrování pole výkazu. SELHÁNÍ DEŠIFROVÁNÍ = VÝjimka a pád celého exportu —
   * dřív se chyba polykala a do výkazu se tichem zkopírovala prázdná hodnota,
   * což je regulátorské riziko (DAC7 výkaz nesmí obsahovat nesmysly).
   */
  private String dec(byte[] v) {
    if (v == null || v.length == 0) return "";
    String s = crypto.decrypt(v);
    return s == null ? "" : s;
  }

  /**
   * CSV buňka: řádky se sploští, hodnota začínající `= + - @` se neutralizuje
   * apostrofem (proti formula injection v tabulkovém procesoru) a hodnoty
   * obsahující oddělovač/uvozovky se citují dle RFC 4180 (zdvojení uvozovek).
   */
  private String esc(String s) {
    if (s == null) return "";
    String v = s.replace("\r", " ").replace("\n", " ");
    String lead = v.stripLeading();
    if (!lead.isEmpty() && "=+-@".indexOf(lead.charAt(0)) >= 0) {
      v = "'" + v;
    }
    if (v.contains(";") || v.contains("\"")) {
      v = "\"" + v.replace("\"", "\"\"") + "\"";
    }
    return v;
  }

  private String xml(String s) {
    if (s == null) return "";
    StringBuilder clean = new StringBuilder(s.length());
    for (int i = 0; i < s.length(); i++) {
      char c = s.charAt(i);
      boolean valid = (c == '\t' || c == '\n' || c == '\r' || c >= 0x20)
          && c != 0xFFFE && c != 0xFFFF;
      if (valid) clean.append(c);
    }
    return clean.toString()
        .replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
  }
}