package cz.bazar.security;

import cz.bazar.exception.ApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Klouzavé okno: limit, expirace okna, omezený růst mapy klíčů. */
class ApiRateLimiterTest {

  private static RateLimitProperties props() {
    RateLimitProperties p = new RateLimitProperties();
    p.setEnabled(true);
    p.setWindowMs(60_000);
    return p;
  }

  @Test
  void allowsUpToMaxThenThrowsRateLimited() {
    var limiter = new ApiRateLimiter(props());
    limiter.check("k", 3, "moc");
    limiter.check("k", 3, "moc");
    limiter.check("k", 3, "moc");

    assertThatThrownBy(() -> limiter.check("k", 3, "moc"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("RATE_LIMITED"));
    // jiný klíč má vlastní okno
    assertThatCode(() -> limiter.check("jiny", 3, "moc")).doesNotThrowAnyException();
  }

  @Test
  void disabledLimiterNeverThrows() {
    var p = props();
    p.setEnabled(false);
    var limiter = new ApiRateLimiter(p);
    for (int i = 0; i < 20; i++) limiter.check("k", 1, "moc");
  }

  @Test
  void windowExpiryFreesCapacity() throws Exception {
    var limiter = new ApiRateLimiter(props());
    limiter.check("k", 1, 60, "moc");
    assertThatThrownBy(() -> limiter.check("k", 1, 60, "moc"))
        .isInstanceOf(ApiException.class);
    Thread.sleep(90);
    assertThatCode(() -> limiter.check("k", 1, 60, "moc")).doesNotThrowAnyException();
  }

  @Test
  void staleKeysAreSweptSoMapStaysBounded() throws Exception {
    var limiter = new ApiRateLimiter(props(), 5);
    for (int i = 0; i < 50; i++) {
      limiter.check("k" + i, 5, 50, "moc");
    }
    Thread.sleep(120);
    limiter.check("cerstvy", 5, 50, "moc"); // > maxKeys → sweep prošlých klíčů

    assertThat(limiter.trackedKeys()).isLessThanOrEqualTo(5);
  }
}
