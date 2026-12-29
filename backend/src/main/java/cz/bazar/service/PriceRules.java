package cz.bazar.service;

import cz.bazar.exception.ApiException;

import java.math.BigDecimal;

/** Spolecná pravidla pro ceny v CZK: presnost, rozsah a validace. */
public final class PriceRules {
  public static final int SCALE = 2;
  public static final BigDecimal MIN_PRICE = new BigDecimal("0.01");
  public static final BigDecimal MAX_PRICE = new BigDecimal("100000000.00");

  private PriceRules() {}

  /** Validuje a normalizuje cenu na 2 desetinna mista; nikdy nezaokrouhluje. */
  public static BigDecimal normalize(BigDecimal raw) {
    if (raw == null) {
      throw ApiException.badRequest("INVALID_PRICE", "Cena je povinná.");
    }
    if (raw.compareTo(MIN_PRICE) < 0) {
      throw ApiException.badRequest("INVALID_PRICE", "Cena musí být alespoň 0,01 Kč.");
    }
    if (raw.compareTo(MAX_PRICE) > 0) {
      throw ApiException.badRequest("INVALID_PRICE", "Cena může být nejvýše 100 000 000 Kč.");
    }
    if (raw.stripTrailingZeros().scale() > SCALE) {
      throw ApiException.badRequest("INVALID_PRICE", "Cena může mít nejvýše 2 desetinná místa.");
    }
    return raw.setScale(SCALE);
  }

  /** Textova podoba ceny s pevnymi 2 desetinnymi misty (bez vedecke notace). */
  public static String format(BigDecimal price) {
    return price == null ? null : price.setScale(SCALE).toPlainString();
  }

  /** České zobrazení ceny do textu zpráv („8 490 Kč“, „1 999,90 Kč“). */
  public static String display(BigDecimal price) {
    if (price == null) return "";
    BigDecimal scaled = price.setScale(SCALE);
    boolean whole = scaled.stripTrailingZeros().scale() <= 0;
    java.text.NumberFormat nf = java.text.NumberFormat.getNumberInstance(java.util.Locale.forLanguageTag("cs-CZ"));
    nf.setMinimumFractionDigits(whole ? 0 : 2);
    nf.setMaximumFractionDigits(whole ? 0 : 2);
    nf.setGroupingUsed(true);
    return nf.format(scaled) + " Kč";
  }
}
