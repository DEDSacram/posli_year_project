package cz.bazar.security;

import cz.bazar.exception.ApiException;
import org.junit.jupiter.api.Test;

import java.time.Duration;

import static org.assertj.core.api.Assertions.*;

class SignedUrlServiceTest {
  private final SignedUrlService svc =
      new SignedUrlService("", "test-secret-key-at-least-32-bytes-long!!");

  @Test
  void signedUrlRoundTripsAndRejectsTamperAndExpiry() {
    String token = svc.create(42L, 7L, Duration.ofMinutes(5));
    var claims = svc.verify(token);
    assertThat(claims.documentId()).isEqualTo(42L);
    assertThat(claims.actorId()).isEqualTo(7L);
    assertThatThrownBy(() -> svc.verify(token + "x")).isInstanceOf(ApiException.class);
    String expired = svc.create(42L, 7L, Duration.ofSeconds(-1));
    assertThatThrownBy(() -> svc.verify(expired)).isInstanceOf(ApiException.class);
  }
}
