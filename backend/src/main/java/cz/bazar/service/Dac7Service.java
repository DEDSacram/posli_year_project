package cz.bazar.service;

import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Daňový výkaz DAC7 (směrnice 2011/16/EU). Všechna data čte výhradně z
 * šifrovaného DAC7 archivu — díky tomu výkaz funguje i po výmazu živého účtu.
 */
@Service
@RequiredArgsConstructor
public class Dac7Service {
  private final Dac7ArchiveService archive;

  public record Row(Long userId, String email, String fullName, String taxId, String ico,
                    String iban, long salesCount, BigDecimal totalAmountCzk, boolean reportable) {}

  public record SaleLine(Long transactionId, Long sellerId, String sellerEmail, Long listingId,
                         String listingTitle, BigDecimal priceCzk, String completedAt, String sellerType) {}

  public List<Row> collect(int year) {
    return mapRows(archive.collect(year, false));
  }

  public List<Row> collectAll(int year) {
    return mapRows(archive.collect(year, true));
  }

  private List<Row> mapRows(List<Dac7ArchiveService.SellerRow> rows) {
    List<Row> out = new ArrayList<>();
    for (var r : rows) {
      out.add(new Row(r.userId(), r.email(), r.fullName(), r.taxId(), r.ico(), r.iban(),
          r.salesCount(), r.totalAmountCzk(), r.reportable()));
    }
    return out;
  }

  public List<SaleLine> saleLines(int year) {
    List<SaleLine> out = new ArrayList<>();
    for (var s : archive.saleLines(year)) {
      out.add(new SaleLine(s.transactionId(), s.sellerId(), s.sellerEmail(), s.listingId(),
          s.listingTitle(), s.priceCzk(), s.completedAt(), s.sellerType()));
    }
    return out;
  }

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
