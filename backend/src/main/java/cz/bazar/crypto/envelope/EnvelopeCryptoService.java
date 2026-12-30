package cz.bazar.crypto.envelope;

import cz.bazar.crypto.AesGcmService;
import org.springframework.stereotype.Service;

import java.nio.ByteBuffer;
import java.security.SecureRandom;

/**
 * Hlavní API pro service vrstvu — envelope šifrování citlivých polí
 * (seller_tax_profile). Formát blobu:
 *
 * <pre>[ key_id: 8 B big-endian ][ IV: 12 B ][ ciphertext + GCM tag ]</pre>
 *
 * <p>Klíčová vlastnost: selhání dešifrace je <b>vždy hlášené</b> (výjimka),
 * nikdy tichý fallback na prázdnou hodnotu — regulátorské výkazy (DAC7) nesmějí
 * obsahovat nesmysly. Data bez platné envelope hlavičky jsou nečitelná.
 */
@Service
public class EnvelopeCryptoService {
  public static final int KEY_ID_LEN = 8;
  public static final int IV_LEN = AesGcmService.IV_LEN; // 12
  public static final int MIN_ENVELOPE_LEN = KEY_ID_LEN + IV_LEN + 16; // + GCM tag

  private final KeyRegistryService keyRegistry;

  public EnvelopeCryptoService(KeyRegistryService keyRegistry) {
    this.keyRegistry = keyRegistry;
  }

  // ---------- public API ----------

  public byte[] encrypt(String plain) {
    if (plain == null) return null;
    return encryptBytes(plain.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  public String decrypt(byte[] blob) {
    if (blob == null || blob.length == 0) return null;
    return new String(decryptBytes(blob), java.nio.charset.StandardCharsets.UTF_8);
  }

  public byte[] encryptBytes(byte[] data) {
    if (data == null) return null;
    return encryptWithKey(keyRegistry.getActiveKey(), data);
  }

  /** Zašifruje data konkrétním klíčem (live DEK nebo DAC7 cohort DEK). */
  public byte[] encryptWithKey(KeyRegistryService.ActiveKey active, byte[] data) {
    if (data == null) return null;
    byte[] iv = new byte[IV_LEN];
    new SecureRandom().nextBytes(iv);
    byte[] ct = AesGcmService.encryptWithKey(active.dek(), iv, data);
    ByteBuffer out = ByteBuffer.allocate(KEY_ID_LEN + IV_LEN + ct.length);
    out.putLong(active.id());          // key_id — verze DEK, kvůli rotaci
    out.put(iv);
    out.put(ct);
    return out.array();
  }

  /** Zašifruje text DAC7 cohort klíčem pro daný rok. */
  public byte[] encryptForArchive(int year, String plain) {
    if (plain == null) return null;
    return encryptWithKey(keyRegistry.getOrCreateArchiveKey(year),
        plain.getBytes(java.nio.charset.StandardCharsets.UTF_8));
  }

  /** key_id z hlavičky blobu (bez dešifrování). */
  public static long keyIdOf(byte[] blob) {
    return readKeyId(blob);
  }

  public byte[] decryptBytes(byte[] blob) {
    if (blob == null || blob.length == 0) return null;
    if (!isEnvelope(blob)) {
      throw new IllegalStateException(
          "Dešifrování selhalo: data nejsou v envelope formátu nebo mají neznámý key_id.");
    }
    long keyId = readKeyId(blob);
    byte[] dek = keyRegistry.getKey(keyId); // cache s TTL → žádný hovor do Vaultu na každý sloupec
    byte[] iv = new byte[IV_LEN];
    byte[] ct = new byte[blob.length - KEY_ID_LEN - IV_LEN];
    System.arraycopy(blob, KEY_ID_LEN, iv, 0, IV_LEN);
    System.arraycopy(blob, KEY_ID_LEN + IV_LEN, ct, 0, ct.length);
    // binární primitiv — doklady (PDF/PNG) se neprovádějí přes UTF-8 String
    return AesGcmService.decryptBytesWithKey(dek, iv, ct); // selhání tagu = výjimka (hlásně)
  }

  // ---------- detekce formátu ----------

  /** Je blob ve formátu envelope (má platnou hlavičku key_id)? */
  public boolean isEnvelope(byte[] blob) {
    if (blob == null || blob.length < MIN_ENVELOPE_LEN) return false;
    long keyId = readKeyId(blob);
    return keyRegistry.keyExists(keyId);
  }

  private static long readKeyId(byte[] blob) {
    return ByteBuffer.wrap(blob, 0, KEY_ID_LEN).getLong();
  }
}
