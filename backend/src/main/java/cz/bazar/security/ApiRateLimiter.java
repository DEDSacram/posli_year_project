package cz.bazar.security;

import cz.bazar.exception.ApiException;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Component;

/** Obecný in-memory rate-limit (klouzavé okno) pro zapisové endpointy: chat, hlášení, rezervace. */
@Component
public class ApiRateLimiter {
  private final RateLimitProperties props;
  private final SlidingWindowRateLimiter limiter;

  @Autowired
  public ApiRateLimiter(RateLimitProperties props) {
    this(props, 10_000);
  }

  ApiRateLimiter(RateLimitProperties props, int maxKeys) {
    this.props = props;
    this.limiter = new SlidingWindowRateLimiter(maxKeys);
  }

  /**
   * @param key      identifikátor klienta (IP, nebo ID uživatele)
   * @param max      maximální počet požadavků v okně
   * @param windowMs délka okna v milisekundách
   * @param msg      česká chybová hláška pro klienta
   */
  public void check(String key, int max, long windowMs, String msg) {
    if (!props.isEnabled()) return;
    if (!limiter.tryAcquire(key, max, windowMs)) {
      throw ApiException.tooMany("RATE_LIMITED", msg);
    }
  }

  /** Stejné jako {@link #check(String, int, long, String)}, ale s oknem z konfigurace. */
  public void check(String key, int max, String msg) {
    check(key, max, props.getWindowMs(), msg);
  }

  /** Pro testy: počet aktuálně sledovaných klíčů. */
  int trackedKeys() {
    return limiter.trackedKeys();
  }
}
