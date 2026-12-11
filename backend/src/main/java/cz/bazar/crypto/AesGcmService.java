package cz.bazar.crypto;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Cipher;
import javax.crypto.spec.GCMParameterSpec;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Base64;

/**
 * AES-GCM primitiv pro šifrování (bytea) a dočasný pomocník pro legacy data.
 *
 * <p><b>Nová šifrování</b> už přes tento servis nevedou — data se šifrují
 * envelope schématem ([key_id|IV|ct], DEK z Vaultu) ve
 * {@code cz.bazar.crypto.envelope.EnvelopeCryptoService}. Třída zde zůstává kvůli:
 * <ul>
 *   <li><b>statickým primitivům</b> ({@link #encryptWithKey}, {@link #decryptWithKey}),
 *       které envelope šifrování používá,</li>
 *   <li><b>legacy dešifrování</b> instancí s globálním klíčem z {@code app.tax-key}
 *       ({@code TAX_ENCRYPTION_KEY}) — slouží výhradně k migraci starých dat na DEK.
 *       (dříve existující vývojový klíč v repozitáři byl odstraněn).</li>
 * </ul>
 */
@Service
public class AesGcmService {
  public static final int IV_LEN = 12;
  public static final int TAG_BITS = 128;

  private final SecretKeySpec key;           // null, pokud tax-key nebyl nastaven

  private static byte[] toKeyBytes(String base64Key) {
    byte[] raw;
    try {
      raw = Base64.getDecoder().decode(base64Key.trim());
    } catch (IllegalArgumentException e) {
      raw = base64Key.getBytes(StandardCharsets.UTF_8);
    }
    if (raw.length != 32) {
      throw new IllegalStateException(
          "TAX_ENCRYPTION_KEY musí mít přesně 32 bajtů (nyní " + raw.length + ").");
    }
    return raw;
  }

  /**
   * Klíč je voluntary: pokud TAX_ENCRYPTION_KEY chybí, servis je „nedostupný"
   * (dešifrování legacy dat selže hláškou) — start aplikace tím ale nespadne,
   * protože nová data se šifrují DEK-em z Vaultu.
   */
  public AesGcmService(@Value("${app.tax-key:}") String base64Key) {
    if (base64Key == null || base64Key.isBlank()) {
      this.key = null;
    } else {
      this.key = new SecretKeySpec(toKeyBytes(base64Key), "AES");
    }
  }

  /** Je nastaven globální klíč pro legacy dešifrování? */
  public boolean isAvailable() {
    return key != null;
  }

  // ---------- statické primitivy (používá je EnvelopeCryptoService) ----------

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

  /** AES-GCM dešifrování s explicitním klíčem; selhání tagu = vyjímmka. */
  public static String decryptWithKey(byte[] key, byte[] iv, byte[] ctWithTag) {
    try {
      Cipher c = Cipher.getInstance("AES/GCM/NoPadding");
      c.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"),
          new GCMParameterSpec(TAG_BITS, iv));
      return new String(c.doFinal(ctWithTag), StandardCharsets.UTF_8);
    } catch (Exception e) {
      throw new IllegalStateException("Dešifrování selhalo.", e);
    }
  }

  /**
   * Totéž jako {@link #decryptWithKey}, ale vrací surové bajty — pro binární data
   * (např. PDF/PNG doklady), která se NESMÍ převádět přes UTF-8 String.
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

  // ---------- legacy instance metody (jen migrace) ----------

  /** Legacy šifrování globálním klíčem — používá se už jen interně, mizí s ním. */
  @Deprecated
  public byte[] encrypt(String plain) {
    if (plain == null) return null;
    if (key == null) throw missingKey();
    byte[] iv = new byte[IV_LEN];
    new SecureRandom().nextBytes(iv);
    byte[] ct = encryptWithKey(key.getEncoded(), iv, plain.getBytes(StandardCharsets.UTF_8));
    byte[] out = new byte[IV_LEN + ct.length];
    System.arraycopy(iv, 0, out, 0, IV_LEN);
    System.arraycopy(ct, 0, out, IV_LEN, ct.length);
    return out;
  }

  /**
   * Legacy dešifrování globálním klíčem (TAX_ENCRYPTION_KEY). Bývalý vývojový
   * klíč z repozitáře byl odstraněn — data jím zašifrovaná už nelze přečíst
   * (šlo o veřejně známý klíč; produkční data jím nikdy neměla být šifrována).
   */
  @Deprecated
  public String decrypt(byte[] data) {
    byte[] plain = decryptBytes(data);
    return plain == null ? null : new String(plain, StandardCharsets.UTF_8);
  }

  /** Binární varianta legacy dešifrování (doklady — bez převodu přes String). */
  @Deprecated
  public byte[] decryptBytes(byte[] data) {
    if (data == null) return null;
    if (key == null) throw missingKey();
    try {
      byte[] iv = Arrays.copyOf(data, IV_LEN);
      byte[] ct = Arrays.copyOfRange(data, IV_LEN, data.length);
      return decryptBytesWithKey(key.getEncoded(), iv, ct);
    } catch (Exception e) {
      throw new IllegalStateException("Dešifrování selhalo.", e);
    }
  }

  private IllegalStateException missingKey() {
    return new IllegalStateException(
        "Legacy klíč (TAX_ENCRYPTION_KEY) není nastaven — stará data nelze přečíst.");
  }

}