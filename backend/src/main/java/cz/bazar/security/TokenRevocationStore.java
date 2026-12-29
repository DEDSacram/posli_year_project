package cz.bazar.security;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.List;

/**
 * Krátkodobé revokační záznamy v Redisu. Klíče se zapisují jen při bezpečnostní
 * události a po TTL samy zmizí; do té doby blokují jen tokeny, které byly vydané
 * před danou událostí. TTL pokrývá celou zbývající platnost access tokenu včetně rezervy.
 */
@Service
public class TokenRevocationStore {
  public static final String REASON_BLOCKED = "blocked";
  public static final String REASON_DELETED = "deleted";

  public enum AccessCheck {
    OK, BLOCKED, DELETED, SESSION_REVOKED, VERSION_MISMATCH
  }

  private final StringRedisTemplate redis;
  private final Duration ttl;

  public TokenRevocationStore(StringRedisTemplate redis,
                              @Value("${app.jwt.access-minutes:15}") long accessMinutes,
                              @Value("${app.jwt.revocation-grace-seconds:30}") long graceSeconds) {
    this.redis = redis;
    this.ttl = Duration.ofMinutes(accessMinutes).plusSeconds(graceSeconds);
  }

  public AccessCheck checkAccess(long userId, String sid, long version) {
    List<String> values = redis.opsForValue().multiGet(List.of(
        userKey(userId), sessionKey(sid), versionKey(userId)));
    if (values == null) {
      throw new IllegalStateException("Redis nevrátil výsledek revocation kontroly.");
    }
    String user = values.get(0);
    if (REASON_DELETED.equals(user)) return AccessCheck.DELETED;
    if (user != null) return AccessCheck.BLOCKED;
    if (values.get(1) != null) return AccessCheck.SESSION_REVOKED;
    String currentVersion = values.get(2);
    if (currentVersion != null) {
      try {
        if (Long.parseLong(currentVersion) != version) return AccessCheck.VERSION_MISMATCH;
      } catch (NumberFormatException e) {
        return AccessCheck.VERSION_MISMATCH;
      }
    }
    return AccessCheck.OK;
  }

  public void setAuthVersion(long userId, long version) {
    redis.opsForValue().set(versionKey(userId), Long.toString(version), ttl);
  }

  public void revokeUser(long userId, String reason) {
    if (!REASON_BLOCKED.equals(reason) && !REASON_DELETED.equals(reason)) {
      throw new IllegalArgumentException("Neznámý důvod revokace uživatele: " + reason);
    }
    redis.opsForValue().set(userKey(userId), reason, ttl);
  }

  /** Odblokování má dle dohody vrátit staré ještě nevypršené access tokeny do platnosti. */
  public void unrevokeUser(long userId) {
    redis.delete(userKey(userId));
  }

  public void revokeSession(String sid) {
    redis.opsForValue().set(sessionKey(sid), "1", ttl);
  }

  public static String userKey(long userId) {
    return "revoked:user:" + userId;
  }

  public static String sessionKey(String sid) {
    return "revoked:sid:" + sid;
  }

  public static String versionKey(long userId) {
    return "authver:" + userId;
  }
}
