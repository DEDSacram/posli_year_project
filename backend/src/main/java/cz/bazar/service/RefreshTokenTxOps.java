package cz.bazar.service;

import cz.bazar.domain.RefreshToken;
import cz.bazar.domain.User;
import cz.bazar.dto.AuthDtos.AuthResponse;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.RefreshTokenRepository;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.JwtService;
import cz.bazar.security.TokenRevocationStore;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * Transakční operace nad refresh tokeny (oddělený bean kvůli proxy transakcím).
 * Všechny operace, které mohou měnit stav session, zamykají nejdřív řádek uživatele;
 * tím je rotace serializovaná s blokací, změnou hesla, smazáním a logoutem.
 */
@Component
@RequiredArgsConstructor
public class RefreshTokenTxOps {

  /** Signál z rotace: použitý token byl už zneplatněný — rodinu je třeba zabít. */
  public static class ReuseDetectedException extends RuntimeException {
    final String familyId;

    public ReuseDetectedException(String familyId) {
      this.familyId = familyId;
    }

    public String familyId() {
      return familyId;
    }
  }

  private final RefreshTokenRepository tokens;
  private final UserRepository users;
  private final JwtService jwt;
  private final TokenRevocationStore revocations;

  @Value("${app.jwt.refresh-days:30}")
  private long refreshDays;

  public record IssuedTokens(String accessToken, String refreshToken) {}

  private record Issued(RefreshToken row, IssuedTokens tokens) {}

  @Transactional
  public IssuedTokens issue(User user) {
    return issueInternal(user, UUID.randomUUID().toString()).tokens();
  }

  @Transactional
  public AuthResponse rotateInTx(String jti, String subject, long tokenVersion) {
    RefreshToken probe = tokens.findByJti(jti).orElseThrow(RefreshTokenTxOps::invalid);
    User user = users.findByIdForUpdate(probe.getUserId()).orElseThrow(RefreshTokenTxOps::invalid);
    RefreshToken row = tokens.findByJtiForUpdate(jti).orElseThrow(RefreshTokenTxOps::invalid);

    OffsetDateTime now = OffsetDateTime.now();
    if (user.getDeletedAt() != null) {
      throw ApiException.unauthorized("ACCOUNT_DELETED", "Účet byl smazán.");
    }
    if (user.isBlocked()) {
      throw ApiException.forbidden("ACCOUNT_BLOCKED", "Účet byl zablokován administrátorem.");
    }
    if (!String.valueOf(user.getId()).equals(subject)) throw invalid();
    if (row.getUserId() == null || !row.getUserId().equals(user.getId())) throw invalid();
    if (user.getAuthVersion() != tokenVersion) throw invalid();
    if (row.getRevokedAt() != null) {
      throw new ReuseDetectedException(row.getFamilyId());
    }
    if (!row.getExpiresAt().isAfter(now)) throw invalid();

    Issued issued = issueInternal(user, row.getFamilyId());
    row.setRevokedAt(now);
    row.setReplacedByJti(issued.row().getJti());
    tokens.save(row);
    return new AuthResponse(user.getId(), issued.tokens().accessToken(), issued.tokens().refreshToken());
  }

  /** Odvolá všechny rodiny uživatele v rámci už otevřené transakce se zamčeným uživatelem. */
  public void revokeAllForUserInTx(User user) {
    OffsetDateTime now = OffsetDateTime.now();
    for (RefreshToken t : tokens.findByUserId(user.getId())) {
      if (t.getRevokedAt() == null) {
        t.setRevokedAt(now);
        tokens.save(t);
      }
    }
  }

  /**
   * Odvolá celou rodinu (logout nebo reuse). Revokační klíč session se zapíše
   * před commitem, takže po úspěšném logoutu už neprojde ani access token session.
   */
  @Transactional
  public void revokeFamily(String familyId) {
    List<RefreshToken> initial = tokens.findByFamilyId(familyId);
    if (initial.isEmpty()) return;
    users.findByIdForUpdate(initial.get(0).getUserId());
    OffsetDateTime now = OffsetDateTime.now();
    for (RefreshToken t : tokens.findByFamilyId(familyId)) {
      if (t.getRevokedAt() == null) {
        t.setRevokedAt(now);
        tokens.save(t);
      }
    }
    revocations.revokeSession(familyId);
  }

  @Transactional(readOnly = true)
  public Optional<String> familyOfJti(String jti) {
    return tokens.findByJti(jti).map(RefreshToken::getFamilyId);
  }

  private Issued issueInternal(User user, String familyId) {
    String jti = UUID.randomUUID().toString();
    String refresh = jwt.refreshToken(user.getId(), jti, user.getAuthVersion());
    RefreshToken row = new RefreshToken();
    row.setUserId(user.getId());
    row.setJti(jti);
    row.setTokenHash(hash(refresh));
    row.setFamilyId(familyId);
    row.setExpiresAt(OffsetDateTime.now().plusDays(refreshDays));
    row.setCreatedAt(OffsetDateTime.now());
    tokens.save(row);
    String access = jwt.accessToken(user.getId(), familyId, user.getAuthVersion(), user.getRoles());
    return new Issued(row, new IssuedTokens(access, refresh));
  }

  static ApiException invalid() {
    return ApiException.unauthorized("INVALID_TOKEN", "Neplatný refresh token.");
  }

  static String hash(String token) {
    try {
      byte[] digest = MessageDigest.getInstance("SHA-256")
          .digest(token.getBytes(StandardCharsets.UTF_8));
      return HexFormat.of().formatHex(digest);
    } catch (NoSuchAlgorithmException e) {
      throw new IllegalStateException("SHA-256 nedostupný", e);
    }
  }
}
