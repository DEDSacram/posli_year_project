package cz.bazar.service;

import cz.bazar.domain.RefreshToken;
import cz.bazar.domain.User;
import cz.bazar.dto.Dtos.AuthResponse;
import cz.bazar.exception.ApiException;
import cz.bazar.repository.RefreshTokenRepository;
import cz.bazar.repository.UserRepository;
import cz.bazar.security.JwtService;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.OffsetDateTime;
import java.util.HexFormat;
import java.util.Optional;
import java.util.UUID;

/**
 * Transakční operace nad refresh tokeny (oddělený bean kvůli proxy transakcím).
 * Záměrně zvlášť: při detekci reuse musí zneplatnění rodiny commitnout, i když
 * původní požadavek končí validační chybou (rollback by revokaci jinak vrátil).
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
    public String familyId() { return familyId; }
  }

  private final RefreshTokenRepository tokens;
  private final UserRepository users;
  private final JwtService jwt;

  @Value("${app.jwt.refresh-days:30}")
  private long refreshDays;

  public record IssuedTokens(String accessToken, String refreshToken) {}

  private record Issued(RefreshToken row, IssuedTokens tokens) {}

  @Transactional
  public IssuedTokens issue(User user) {
    return issueInternal(user, UUID.randomUUID().toString()).tokens();
  }

  @Transactional
  public AuthResponse rotateInTx(String jti, String subject) {
    RefreshToken row = tokens.findByJtiForUpdate(jti)
        .orElseThrow(RefreshTokenTxOps::invalid);
    OffsetDateTime now = OffsetDateTime.now();
    if (row.getRevokedAt() != null) {
      throw new ReuseDetectedException(row.getFamilyId());
    }
    if (!row.getExpiresAt().isAfter(now)) throw invalid();
    User user = users.findById(row.getUserId()).orElseThrow(RefreshTokenTxOps::invalid);
    if (!String.valueOf(user.getId()).equals(subject)) throw invalid();
    if (user.getDeletedAt() != null || user.isBlocked()) {
      throw ApiException.forbidden("ACCOUNT_BLOCKED", "Účet byl smazán nebo zablokován.");
    }
    Issued issued = issueInternal(user, row.getFamilyId());
    row.setRevokedAt(now);
    row.setReplacedByJti(issued.row().getJti());
    tokens.save(row);
    return new AuthResponse(user.getId(), issued.tokens().accessToken(), issued.tokens().refreshToken());
  }

  @Transactional
  public void revokeFamily(String familyId) {
    OffsetDateTime now = OffsetDateTime.now();
    for (RefreshToken t : tokens.findByFamilyId(familyId)) {
      if (t.getRevokedAt() == null) {
        t.setRevokedAt(now);
        tokens.save(t);
      }
    }
  }

  @Transactional(readOnly = true)
  public Optional<String> familyOfJti(String jti) {
    return tokens.findByJti(jti).map(RefreshToken::getFamilyId);
  }

  private Issued issueInternal(User user, String familyId) {
    String jti = UUID.randomUUID().toString();
    String refresh = jwt.refreshToken(user.getId(), user.getEmail(), jti);
    RefreshToken row = new RefreshToken();
    row.setUserId(user.getId());
    row.setJti(jti);
    row.setTokenHash(hash(refresh));
    row.setFamilyId(familyId);
    row.setExpiresAt(OffsetDateTime.now().plusDays(refreshDays));
    row.setCreatedAt(OffsetDateTime.now());
    tokens.save(row);
    String access = jwt.accessToken(user.getId(), user.getEmail(), user.isAdmin());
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
