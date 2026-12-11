package cz.bazar.security;

import cz.bazar.exception.ApiException;
import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Limit přihlášení na IP podle konfigurace. */
class LoginRateLimiterTest {

  @Test
  void loginLimitFromPropertiesIsEnforcedPerIp() {
    var p = new RateLimitProperties();
    p.setEnabled(true);
    p.setLogin(2);
    var limiter = new LoginRateLimiter(p);

    limiter.check("1.2.3.4");
    limiter.check("1.2.3.4");
    assertThatThrownBy(() -> limiter.check("1.2.3.4"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("RATE_LIMITED"));
    assertThatCode(() -> limiter.check("5.6.7.8")).doesNotThrowAnyException();
  }
}
