package cz.bazar.crypto;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.TreeMap;

/**
 * Deterministický HMAC-SHA256 blind index pro přesné vyhledávání podle e-mailu
 * (login, registrace, admin exact-match). Klíče jsou verzované; během rotace
 * se přijímají všechny nakonfigurované verze a aktivní je nejvyšší verze.
 */
@Service
public class BlindIndexService {
  private static final int KEY_LEN = 32;
  private final Map<Integer, byte[]> keys = new TreeMap<>();
  private final int activeVersion;

  public BlindIndexService(@Value("${app.email.blind-index-keys:}") String spec) {
    if (spec == null || spec.isBlank()) {
      throw new IllegalStateException(
          "EMAIL_BLIND_INDEX_KEYS není nastaveno (formát '1:base64key[,2:base64key]').");
    }
    for (String item : spec.split(",")) {
      String trimmed = item.trim();
      if (trimmed.isEmpty()) continue;
      int colon = trimmed.indexOf(':');
      if (colon <= 0) throw new IllegalStateException("Neplatný formát EMAIL_BLIND_INDEX_KEYS.");
      int version;
      try {
        version = Integer.parseInt(trimmed.substring(0, colon).trim());
      } catch (NumberFormatException e) {
        throw new IllegalStateException("Neplatná verze blind-index klíče.");
      }
      byte[] key;
      try {
        key = Base64.getDecoder().decode(trimmed.substring(colon + 1).trim());
      } catch (IllegalArgumentException e) {
        throw new IllegalStateException("Blind-index klíč není platný base64.");
      }
      if (key.length != KEY_LEN) {
        throw new IllegalStateException("Blind-index klíč v" + version + " musí mít 32 bajtů.");
      }
      keys.put(version, key);
    }
    if (keys.isEmpty()) throw new IllegalStateException("EMAIL_BLIND_INDEX_KEYS neobsahuje žádný klíč.");
    activeVersion = ((TreeMap<Integer, byte[]>) keys).lastKey();
  }

  public static String normalize(String email) {
    return email == null ? "" : email.trim().toLowerCase(Locale.ROOT);
  }

  /** HMAC-SHA256 s aktivní verzí klíče. */
  public byte[] activeHmac(String email) {
    return hmac(email, activeVersion);
  }

  public int activeVersion() {
    return activeVersion;
  }

  public byte[] hmac(String email, int version) {
    byte[] key = keys.get(version);
    if (key == null) throw new IllegalStateException("Neznámá verze blind-index klíče: " + version);
    return hmacWithKey(normalize(email), key);
  }

  public byte[] hmacWithKey(String normalizedWithKey, byte[] key) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(key, "HmacSHA256"));
      return mac.doFinal(normalizedWithKey.getBytes(StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new IllegalStateException("HMAC-SHA256 selhal.", e);
    }
  }

  public byte[] hmacWithKey(String email, int version) {
    byte[] key = keys.get(version);
    if (key == null) throw new IllegalStateException("Neznámá verze blind-index klíče: " + version);
    return hmacWithKey(normalize(email), key);
  }

  /** Kandidáti pro lookup během rotace klíčů (aktivní + starší verze). */
  public List<byte[]> candidates(String email) {
    List<byte[]> out = new ArrayList<>();
    for (Map.Entry<Integer, byte[]> e : keys.entrySet()) {
      out.add(hmacWithKey(normalize(email), e.getValue()));
    }
    return out;
  }

  public List<Integer> versions() {
    return new ArrayList<>(keys.keySet());
  }
}
