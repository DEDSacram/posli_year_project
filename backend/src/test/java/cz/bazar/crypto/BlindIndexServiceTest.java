package cz.bazar.crypto;

import org.junit.jupiter.api.Test;

import java.util.Base64;

import static org.assertj.core.api.Assertions.*;

class BlindIndexServiceTest {
  private static final String K1 = Base64.getEncoder().encodeToString(new byte[32]);
  private static final String K2 = Base64.getEncoder().encodeToString("01234567890123456789012345678901".getBytes());

  @Test
  void hmacIsDeterministicNormalizedAndVersioned() {
    BlindIndexService svc = new BlindIndexService("1:" + K1 + ",2:" + K2);
    assertThat(svc.activeVersion()).isEqualTo(2);
    assertThat(svc.activeHmac("  User@Example.CZ ")).hasSize(32);
    assertThat(svc.activeHmac("user@example.cz")).isEqualTo(svc.activeHmac("USER@EXAMPLE.CZ"));
    assertThat(svc.hmac("user@example.cz", 1)).isNotEqualTo(svc.hmac("user@example.cz", 2));
    assertThat(svc.candidates("user@example.cz")).hasSize(2);
  }

  @Test
  void invalidOrMissingKeysFailFast() {
    assertThatThrownBy(() -> new BlindIndexService("")).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new BlindIndexService("1:not-base64")).isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new BlindIndexService("1:" + Base64.getEncoder().encodeToString(new byte[16])))
        .isInstanceOf(IllegalStateException.class);
  }
}
