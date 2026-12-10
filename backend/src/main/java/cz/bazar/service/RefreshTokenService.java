package cz.bazar.service;

import cz.bazar.domain.User;
import cz.bazar.dto.Dtos.AuthResponse;
import cz.bazar.exception.ApiException;
import cz.bazar.security.JwtService;
import cz.bazar.service.RefreshTokenTxOps.IssuedTokens;
import cz.bazar.service.RefreshTokenTxOps.ReuseDetectedException;
import io.jsonwebtoken.Claims;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.stereotype.Service;

/**
 * Vydávání, rotace a odvolávání refresh tokenů.
 *
 * Každý refresh token je evidovaný v DB (jen SHA-256 hash). Při obnově se starý
 * token zneplatní a vydá nový ze stejné rodiny; použití již zneplatněného tokenu
 * (reuse) se považuje za krádež a zneplatní celou rodinu. Uživatelé se po
 * nasazení přihlásí znovu — staré tokeny bez `jti` evidence nemají.
 *
 * Transakční práci dělá {@link RefreshTokenTxOps}; tahle třída jen orchestruje,
 * aby zneplatnění rodiny při reuse commitlo ve vlastní transakci.
 */
@Service
@RequiredArgsConstructor
@Slf4j
public class RefreshTokenService {
  private final RefreshTokenTxOps txOps;
  private final JwtService jwt;

  /** Vydá nový pár tokenů v nové rodině (registrace / přihlášení). */
  public IssuedTokens issue(User user) {
    return txOps.issue(user);
  }

  /** Vymění platný refresh token za nový pár; starý zneplatní (rotace). */
  public AuthResponse rotate(String rawToken) {
    Claims claims = parseOrInvalid(rawToken);
    if (!"refresh".equals(claims.get("typ", String.class))) throw invalid();
    String jti = claims.getId();
    if (jti == null) throw invalid();
    try {
      return txOps.rotateInTx(jti, claims.getSubject());
    } catch (ReuseDetectedException reuse) {
      log.warn("Refresh token reuse detected (jti={}), revoking family {}",
          jti, reuse.familyId());
      txOps.revokeFamily(reuse.familyId());
      throw invalid();
    }
  }

  /** Odhlášení: zneplatní celou rodinu daného tokenu. Neplatný token tiše přejde. */
  public void revokeFamilyOf(String rawToken) {
    try {
      String jti = jwt.parse(rawToken).getId();
      if (jti == null) return;
      txOps.familyOfJti(jti).ifPresent(txOps::revokeFamily);
    } catch (RuntimeException ignored) {
      // odhlášení s neplatným tokenem není chyba
    }
  }

  private Claims parseOrInvalid(String rawToken) {
    try {
      return jwt.parse(rawToken);
    } catch (RuntimeException e) {
      throw invalid();
    }
  }

  private static ApiException invalid() {
    return ApiException.unauthorized("INVALID_TOKEN", "Neplatný refresh token.");
  }
}
