package cz.bazar.security;

import io.jsonwebtoken.Claims;
import io.jsonwebtoken.Jwts;
import io.jsonwebtoken.security.Keys;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Service;

import javax.crypto.SecretKey;
import java.nio.charset.StandardCharsets;
import java.util.Date;

@Service
public class JwtService {
  public static final String CLAIM_TYPE = "typ";
  public static final String CLAIM_SID = "sid";
  public static final String CLAIM_VERSION = "ver";
  public static final String CLAIM_ROLES = "roles";
  public static final String TYPE_ACCESS = "access";
  public static final String TYPE_REFRESH = "refresh";

  private final SecretKey key;
  private final long accessMs;
  private final long refreshMs;

  /** Hodnoty z reposáře / .env.example — s nimi nesmí aplikace nikdy běžet. */
  private static final java.util.Set<String> KNOWN_DEFAULT_SECRETS = java.util.Set.of(
      "dev-only-secret-key-min-32-bytes-long-0123456789",
      "CHANGEME-min-32-bytes-long-random-secret");

  public JwtService(@Value("${app.jwt.secret}") String secret,
                    @Value("${app.jwt.access-minutes:15}") long accessMinutes,
                    @Value("${app.jwt.refresh-days:30}") long refreshDays) {
    if (secret == null || secret.isBlank()) {
      throw new IllegalStateException("JWT_SECRET není nastaven — aplikace bez něj odmítá startovat.");
    }
    if (KNOWN_DEFAULT_SECRETS.contains(secret)) {
      throw new IllegalStateException("JWT_SECRET má výchozí hodnotu z repozitáře — nastavte vlastní (>= 32 bajtů).");
    }
    byte[] bytes = secret.getBytes(StandardCharsets.UTF_8);
    if (bytes.length < 32) {
      throw new IllegalStateException("JWT_SECRET musí mít alespoň 32 bajtů (nyní " + bytes.length + ").");
    }
    this.key = Keys.hmacShaKeyFor(bytes);
    this.accessMs = accessMinutes * 60_000L;
    this.refreshMs = refreshDays * 24L * 3600_000L;
  }

  /**
   * Access token nese jen to, co filtr skutečně ověřuje: stabilní ID uživatele,
   * session (rodinu refresh tokenu), verzi oprávnění a role. E-mail ani jti se
   * nepoužívají, proto v tokenu nejsou.
   */
  public String accessToken(Long userId, String sid, long authVersion,
                             java.util.Collection<String> roles) {
    long now = System.currentTimeMillis();
    return Jwts.builder()
        .subject(String.valueOf(userId))
        .claim(CLAIM_TYPE, TYPE_ACCESS)
        .claim(CLAIM_SID, sid)
        .claim(CLAIM_VERSION, authVersion)
        .claim(CLAIM_ROLES, roles == null ? java.util.List.of() : java.util.List.copyOf(roles))
        .expiration(new Date(now + accessMs))
        .signWith(key)
        .compact();
  }

  /** Refresh token potřebuje jti pro evidenci/rotaci a verzi pro kontrolu proti DB. */
  public String refreshToken(Long userId, String jti, long authVersion) {
    long now = System.currentTimeMillis();
    return Jwts.builder()
        .id(jti)
        .subject(String.valueOf(userId))
        .claim(CLAIM_TYPE, TYPE_REFRESH)
        .claim(CLAIM_VERSION, authVersion)
        .expiration(new Date(now + refreshMs))
        .signWith(key)
        .compact();
  }

  public Claims parse(String token) {
    return Jwts.parser().verifyWith(key).build().parseSignedClaims(token).getPayload();
  }

  /** Číselný claim může JSON dekódovat jako Integer nebo Long; sjednotíme na long. */
  public static Long longClaim(Claims claims, String name) {
    Object value = claims.get(name);
    if (value instanceof Number n) return n.longValue();
    if (value instanceof String s) {
      try {
        return Long.parseLong(s);
      } catch (NumberFormatException ignored) {
        return null;
      }
    }
    return null;
  }
}
