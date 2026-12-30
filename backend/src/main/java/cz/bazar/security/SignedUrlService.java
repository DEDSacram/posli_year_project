package cz.bazar.security;

import cz.bazar.exception.ApiException;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;

/** Krátkodobě podepsané URL pro stažení KYC dokumentu (bez přihlašovací hlavičky). */
@Service
public class SignedUrlService {
  private final byte[] secret;

  public SignedUrlService(@Value("${app.files.signing-secret:}") String secret,
                          @Value("${app.jwt.secret:}") String jwtSecret) {
    String effective = (secret == null || secret.isBlank()) ? jwtSecret : secret;
    if (effective == null || effective.length() < 32) {
      throw new IllegalStateException("Chybí podpisový klíč pro signed URLs (min. 32 znaků).");
    }
    this.secret = effective.getBytes(StandardCharsets.UTF_8);
  }

  public record Claims(long documentId, long actorId, long expiresAtEpoch) {}

  public String create(long documentId, long actorId, Duration ttl) {
    long exp = Instant.now().plus(ttl).getEpochSecond();
    String payload = documentId + ":" + actorId + ":" + exp;
    String body = b64(payload.getBytes(StandardCharsets.UTF_8));
    return body + "." + b64(sign(body));
  }

  public Claims verify(String token) {
    if (token == null || token.isBlank()) throw invalid();
    try {
      int dot = token.indexOf('.');
      if (dot <= 0) throw invalid();
      String body = token.substring(0, dot);
      byte[] given = Base64.getUrlDecoder().decode(token.substring(dot + 1));
      if (!MessageDigest.isEqual(sign(body), given)) throw invalid();
      String payload = new String(Base64.getUrlDecoder().decode(body), StandardCharsets.UTF_8);
      String[] parts = payload.split(":");
      if (parts.length != 3) throw invalid();
      long exp = Long.parseLong(parts[2]);
      if (Instant.now().getEpochSecond() > exp) throw invalid();
      return new Claims(Long.parseLong(parts[0]), Long.parseLong(parts[1]), exp);
    } catch (ApiException e) {
      throw e;
    } catch (RuntimeException e) {
      throw invalid();
    }
  }

  private byte[] sign(String body) {
    try {
      Mac mac = Mac.getInstance("HmacSHA256");
      mac.init(new SecretKeySpec(secret, "HmacSHA256"));
      return mac.doFinal(body.getBytes(StandardCharsets.UTF_8));
    } catch (Exception e) {
      throw new IllegalStateException("Podpis signed URL selhal.", e);
    }
  }

  private static String b64(byte[] data) {
    return Base64.getUrlEncoder().withoutPadding().encodeToString(data);
  }

  private static ApiException invalid() {
    return ApiException.badRequest("INVALID_SIGNED_URL", "Odkaz je neplatný nebo vypršel.");
  }
}
