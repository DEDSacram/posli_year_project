package cz.bazar.crypto;

import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;

import static org.assertj.core.api.Assertions.*;

/** AES-GCM primitivy: roundtrip, detekce manipulace a chybný klíč. */
class AesGcmServiceTest {

  private static byte[] key(int offset) {
    byte[] key = new byte[32];
    for (int i = 0; i < 32; i++) key[i] = (byte) (i + offset);
    return key;
  }

  private static byte[] iv() {
    byte[] iv = new byte[AesGcmService.IV_LEN];
    new SecureRandom().nextBytes(iv);
    return iv;
  }

  @Test
  void encryptThenDecryptRoundTrip() {
    byte[] key = key(0);
    byte[] iv = iv();
    byte[] ct = AesGcmService.encryptWithKey(key, iv, "tajné číslo".getBytes(StandardCharsets.UTF_8));

    assertThat(ct).isNotEqualTo("tajné číslo".getBytes(StandardCharsets.UTF_8));
    assertThat(new String(AesGcmService.decryptBytesWithKey(key, iv, ct), StandardCharsets.UTF_8))
        .isEqualTo("tajné číslo");
  }

  @Test
  void binaryRoundTrip() {
    byte[] data = new byte[2048];
    new SecureRandom().nextBytes(data);
    byte[] key = key(0);
    byte[] iv = iv();
    byte[] ct = AesGcmService.encryptWithKey(key, iv, data);

    assertThat(AesGcmService.decryptBytesWithKey(key, iv, ct)).isEqualTo(data);
  }

  @Test
  void tamperedCiphertextFailsDecrypt() {
    byte[] key = key(0);
    byte[] iv = iv();
    byte[] ct = AesGcmService.encryptWithKey(key, iv, "tajne".getBytes(StandardCharsets.UTF_8));
    ct[ct.length - 1] ^= 0x01; // změna autentizačního tagu

    assertThatThrownBy(() -> AesGcmService.decryptBytesWithKey(key, iv, ct))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("Dešifrování selhalo");
  }

  @Test
  void wrongKeyCannotDecrypt() {
    byte[] iv = iv();
    byte[] ct = AesGcmService.encryptWithKey(key(0), iv, "tajne".getBytes(StandardCharsets.UTF_8));

    assertThatThrownBy(() -> AesGcmService.decryptBytesWithKey(key(1), iv, ct))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void generatedKeyHas32Bytes() {
    assertThat(AesGcmService.generateKey()).hasSize(32);
  }
}
