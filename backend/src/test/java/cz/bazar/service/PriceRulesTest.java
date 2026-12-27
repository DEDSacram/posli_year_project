package cz.bazar.service;

import cz.bazar.exception.ApiException;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class PriceRulesTest {

  @Test
  void normalizesAcceptedPricesToTwoDecimals() {
    assertThat(PriceRules.normalize(new BigDecimal("1999.9")))
        .isEqualByComparingTo("1999.90").hasScaleOf(2);
    assertThat(PriceRules.normalize(new BigDecimal("0.01")))
        .isEqualByComparingTo("0.01").hasScaleOf(2);
    assertThat(PriceRules.normalize(new BigDecimal("100000000.00")))
        .isEqualByComparingTo("100000000.00").hasScaleOf(2);
    assertThat(PriceRules.normalize(new BigDecimal("500")))
        .isEqualByComparingTo("500.00").hasScaleOf(2);
  }

  @Test
  void rejectsPricesOutOfRangeOrWithTooManyDecimals() {
    for (String raw : new String[]{"0", "0.00", "0.001", "1.234", "100000000.01"}) {
      assertThatThrownBy(() -> PriceRules.normalize(new BigDecimal(raw)))
          .as(raw)
          .isInstanceOfSatisfying(ApiException.class,
              e -> assertThat(e.getCode()).isEqualTo("INVALID_PRICE"));
    }
    assertThatThrownBy(() -> PriceRules.normalize(null))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_PRICE"));
  }

  @Test
  void formatsWithoutScientificNotationAndWithTwoDecimals() {
    assertThat(PriceRules.format(new BigDecimal("1500"))).isEqualTo("1500.00");
    assertThat(PriceRules.format(new BigDecimal("0.5"))).isEqualTo("0.50");
    assertThat(PriceRules.format(null)).isNull();
  }
}
