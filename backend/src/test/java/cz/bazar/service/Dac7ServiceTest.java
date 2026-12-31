package cz.bazar.service;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;

/** DAC7 výkaz čte pouze z archivu; testy ověřují mapování, agregaci a bezpečné formáty. */
class Dac7ServiceTest {
  private Dac7ArchiveService archive;
  private Dac7Service service;

  @BeforeEach
  void setUp() {
    archive = mock(Dac7ArchiveService.class);
    service = new Dac7Service(archive);
  }

  private static Dac7ArchiveService.SellerRow seller(long id, String email, String name,
                                                    long count, String total, boolean reportable) {
    return new Dac7ArchiveService.SellerRow(id, email, name, "CZ123", "12345678",
        "CZ6508000000192000145399", count, new BigDecimal(total), reportable);
  }

  private void stubRows(Dac7ArchiveService.SellerRow... rows) {
    when(archive.collect(2025, false)).thenReturn(java.util.Arrays.stream(rows).filter(Dac7ArchiveService.SellerRow::reportable).toList());
    when(archive.collect(2025, true)).thenReturn(List.of(rows));
  }

  @Test
  void collectUsesArchiveAndKeepsOnlyReportableRows() {
    stubRows(seller(1L, "a@test.cz", "Jan Novák", 29, "49000.00", false),
        seller(2L, "b@test.cz", "Petr Svoboda", 30, "1000.00", true));
    var rows = service.collect(2025);
    assertThat(rows).hasSize(1);
    assertThat(rows.get(0).userId()).isEqualTo(2L);
    assertThat(rows.get(0).salesCount()).isEqualTo(30L);
    assertThat(rows.get(0).reportable()).isTrue();
  }

  @Test
  void collectAllKeepsSellersBelowThreshold() {
    stubRows(seller(1L, "a@test.cz", "Jan Novák", 1, "100.00", false),
        seller(2L, "b@test.cz", "Petr Svoboda", 30, "100.00", true));
    assertThat(service.collectAll(2025)).hasSize(2);
    assertThat(service.collectAll(2025).get(0).reportable()).isFalse();
    assertThat(service.collectAll(2025).get(1).reportable()).isTrue();
  }

  @Test
  void summaryAggregatesWholeYear() {
    stubRows(seller(1L, "a@test.cz", "Jan Novák", 30, "60000.00", true),
        seller(2L, "b@test.cz", "Petr Svoboda", 5, "5000.00", false));
    var s = service.summary(2025);
    assertThat(s.year()).isEqualTo(2025);
    assertThat(s.sellerCount()).isEqualTo(2);
    assertThat(s.reportableSellerCount()).isEqualTo(1L);
    assertThat(s.totalSales()).isEqualTo(35L);
    assertThat(s.totalAmountCzk()).isEqualTo(new BigDecimal("65000.00"));
    assertThat(s.countThreshold()).isEqualTo(SellerService.DAC7_COUNT_THRESHOLD);
  }

  @Test
  void csvContainsTaxIdentifiersAndQuotesSemicolon() {
    stubRows(seller(1L, "a@test.cz", "Jan; Novák", 30, "1000.00", true));
    String csv = service.exportCsv(2025);
    assertThat(csv).startsWith("user_id;email;full_name;tax_id;ico;iban;sales_count");
    assertThat(csv).contains("\"Jan; Novák\"").contains("CZ123").contains("12345678");
    assertThat(csv).contains("CZ6508000000192000145399");
  }

  @Test
  void csvNeutralizesSpreadsheetFormulas() {
    stubRows(seller(1L, "=HYPERLINK(\"evil\").test.cz", "Jan Novák", 30, "1000.00", true));
    String csv = service.exportCsv(2025);
    assertThat(csv).contains("'=HYPERLINK");
  }

  @Test
  void xmlEscapesMarkupAndStripsInvalidControlChars() {
    stubRows(seller(1L, "a<b>&\"c\".test.cz", "Jan \u0001 <Novák>", 30, "1000.00", true));
    String xml = service.exportXml(2025);
    assertThat(xml).contains("<dac7 year=\"2025\">");
    assertThat(xml).contains("a&lt;b&gt;&amp;&quot;c&quot;.test.cz");
    assertThat(xml).contains("Jan  &lt;Novák&gt;");
    assertThat(xml).doesNotContain("a<b>").doesNotContain("\u0001");
  }

  @Test
  void detailExportListsIndividualArchivedSales() {
    when(archive.saleLines(2025)).thenReturn(List.of(
        new Dac7ArchiveService.SaleLine(1L, 2L, "seller@test.cz", 3L, "Kočárek",
            new BigDecimal("1500.50"), "2025-06-01T10:00:00+02:00", "trader")));
    String csv = service.exportSalesCsv(2025);
    assertThat(csv).startsWith("transaction_id;seller_id;seller_email;listing_id;price_czk");
    assertThat(csv).contains(";2;seller@test.cz;3;1500.50;").contains("trader");
    assertThat(service.exportSalesXml(2025)).contains("<priceCzk>1500.50</priceCzk>");
  }
}
