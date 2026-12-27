package cz.bazar.crypto;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.security.SecureRandom;

/**
 * AES-GCM primitivy pro envelope šifrování citlivých polí.
 *
 * <p>Data se šifrují envelope schématem ([key_id|IV|ct], DEK z Vaultu) ve
 * {@code cz.bazar.crypto.envelope.EnvelopeCryptoService}. Třída poskytuje
 * statické kryptografické operace nad explicitním klíčem a generování DEK.
 */
public final class AesGcmService {
  private AesGcmService() {}

  public static final int IV_LEN = 12;
  public static final int TAG_BITS = 128;

  /** AES-GCM šifrování s explicitním klíčem; vrací [ct+tag] bez IV. */
  public static byte[] encryptWithKey(byte[] key, byte[] iv, byte[] data) {
    try {
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(key, "AES"),
          new GCMParameterSpec(TAG_BITS, iv));
      return c.doFinal(data);
    } catch (Exception e) {
      throw new IllegalStateException("Šifrování selhalo.", e);
    }
  }

  /**
   * AES-GCM dešifrování s explicitním klíčem; vrací surové bajty (např. pro
   * binární doklady PDF/PNG, které se nesmějí převádět přes UTF-8 String).
   * Selhání tagu = výjimka.
   */
  public static byte[] decryptBytesWithKey(byte[] key, byte[] iv, byte[] ctWithTag) {
    try {
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
          new GCMParameterSpec(TAG_BITS, iv));
      return c.doFinal(ctWithTag);
    } catch (Exception e) {
      throw new IllegalStateException("Dešifrování selhalo.", e);
    }
  }

  /** Náhodný 32B DEK. */
  public static byte[] generateKey() {
    byte[] dek = new byte[32];
    new SecureRandom().nextBytes(dek);
    return dek;
  }
}
