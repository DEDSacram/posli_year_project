package cz.bazar.service;

import cz.bazar.dto.AuthDtos.AuthResponse;
import cz.bazar.exception.ApiException;
import cz.bazar.security.JwtService;
import cz.bazar.service.RefreshTokenTxOps.ReuseDetectedException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/**
 * Orchestrace rotace: validace vstupu a reakce na reuse.
 * Samotnou DB logiku rotace/revokace kryje AuthTokenIT.
 */
class RefreshTokenServiceTest {

  private JwtService jwt;
  private RefreshTokenTxOps txOps;
  private RefreshTokenService service;

  @BeforeEach
  void setUp() {
    jwt = new JwtService("test-secret-key-at-least-32-bytes-long!!", 15, 30);
    txOps = mock(RefreshTokenTxOps.class);
    service = new RefreshTokenService(txOps, jwt);
  }

  @Test
  void odpadkovy_token_je_401_a_transakce_se_nevolaji() {
    assertThatThrownBy(() -> service.rotate("tohle-neni-token"))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_TOKEN"));
    verify(txOps, never()).rotateInTx(org.mockito.ArgumentMatchers.any(),
        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong());
  }

  @Test
  void pristupovy_token_jako_refresh_neprojde() {
    String access = jwt.accessToken(5L, "sid-1", 0L, java.util.Set.of());
    assertThatThrownBy(() -> service.rotate(access))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_TOKEN"));
  }

  @Test
  void platny_token_deleguje_rotaci_s_jti_subjektem_a_verzi() {
    String raw = jwt.refreshToken(5L, "jti-1", 4L);
    AuthResponse expected = new AuthResponse(5L, "a2", "r2");
    when(txOps.rotateInTx("jti-1", "5", 4L)).thenReturn(expected);

    assertThat(service.rotate(raw)).isEqualTo(expected);
  }

  @Test
  void reuse_tokenu_zneplatni_rodinu_a_vrati_401() {
    String raw = jwt.refreshToken(5L, "jti-1", 0L);
    when(txOps.rotateInTx(org.mockito.ArgumentMatchers.any(),
        org.mockito.ArgumentMatchers.any(), org.mockito.ArgumentMatchers.anyLong()))
        .thenThrow(new ReuseDetectedException("rodina-1"));

    assertThatThrownBy(() -> service.rotate(raw))
        .isInstanceOfSatisfying(ApiException.class,
            e -> assertThat(e.getCode()).isEqualTo("INVALID_TOKEN"));
    verify(txOps).revokeFamily("rodina-1");
  }

  @Test
  void odhlaseni_zneplatni_rodinu_a_odpadek_ignoruje() {
    String raw = jwt.refreshToken(5L, "jti-1", 0L);
    when(txOps.familyOfJti("jti-1")).thenReturn(Optional.of("rodina-9"));

    service.revokeFamilyOf(raw);
    service.revokeFamilyOf("nesmysl");

    verify(txOps).revokeFamily("rodina-9");
  }
}
