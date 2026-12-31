package cz.bazar.service;

import cz.bazar.domain.User;
import cz.bazar.dto.AuthDtos.AuthResponse;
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
 * (reuse) se považuje za krádež a zneplatní celou rodinu včetně access tokenů
 * vázaných na její sid.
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
    if (!JwtService.TYPE_REFRESH.equals(claims.get(JwtService.CLAIM_TYPE, String.class))) throw invalid();
    if (claims.getId() == null || claims.getSubject() == null) throw invalid();
    Long ver = JwtService.longClaim(claims, JwtService.CLAIM_VERSION);
    if (ver == null) throw invalid();
    try {
      return txOps.rotateInTx(claims.getId(), claims.getSubject(), ver);
    } catch (ReuseDetectedException reuse) {
      log.warn("Refresh token reuse detected (jti={}), revoking family {}",
          claims.getId(), reuse.familyId());
      txOps.revokeFamily(reuse.familyId());
      throw invalid();
    }
  }

  /** Odhlášení: zneplatní celou rodinu a access tokeny dané session. Neplatný token tiše přejde. */
  public void revokeFamilyOf(String rawToken) {
    String jti;
    try {
      Claims claims = jwt.parse(rawToken);
      if (!JwtService.TYPE_REFRESH.equals(claims.get(JwtService.CLAIM_TYPE, String.class))) return;
      jti = claims.getId();
    } catch (RuntimeException ignored) {
      // odhlášení s neplatným tokenem není chyba
      return;
    }
    if (jti == null) return;
    // DB/Redis chyby už nesmí tiše skončit úspěšným logoutem.
    txOps.familyOfJti(jti).ifPresent(txOps::revokeFamily);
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
