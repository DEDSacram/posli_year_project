package cz.bazar.security;

import cz.bazar.exception.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Rate-limit pro /auth/login: {@code app.rate-limit.login} pokusů / okno / IP. */
@Component
public class LoginRateLimiter {
  private final RateLimitProperties props;
  private final SlidingWindowRateLimiter limiter;

  @Autowired
  public LoginRateLimiter(RateLimitProperties props) {
    this(props, 10_000);
  }

  LoginRateLimiter(RateLimitProperties props, int maxKeys) {
    this.props = props;
    this.limiter = new SlidingWindowRateLimiter(maxKeys);
  }

  public void check(String ip) {
    if (!props.isEnabled()) return;
    if (!limiter.tryAcquire(ip, props.getLogin(), props.getWindowMs())) {
      throw ApiException.tooMany("RATE_LIMITED", "Příliš mnoho pokusů o přihlášení. Zkuste to později.");
    }
  }
}
