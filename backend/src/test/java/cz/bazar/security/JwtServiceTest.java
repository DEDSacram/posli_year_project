package cz.bazar.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Tajné klíče a přesný obsah claimů: jen hodnoty, které ověření skutečně používá. */
class JwtServiceTest {

  private static final String GOOD = "test-secret-key-at-least-32-bytes-long!!";

  @Test
  void access_token_obsahuje_jen_pouzivane_claimy() {
    JwtService jwt = new JwtService(GOOD, 15, 30);
    String token = jwt.accessToken(7L, "session-1", 3L, java.util.Set.of("ADMIN"));
    var claims = jwt.parse(token);

    assertThat(claims.getSubject()).isEqualTo("7");
    assertThat(claims.get("typ", String.class)).isEqualTo("access");
    assertThat(claims.get("sid", String.class)).isEqualTo("session-1");
    assertThat(JwtService.longClaim(claims, "ver")).isEqualTo(3L);
    assertThat(claims.get("roles", java.util.List.class)).containsExactly("ADMIN");
    assertThat(claims.get("email")).isNull();
    assertThat(claims.getId()).isNull();
    assertThat(claims.getIssuedAt()).isNull();
  }

  @Test
  void refresh_token_obsahuje_jti_verzi_a_zadna_access_data() {
    JwtService jwt = new JwtService(GOOD, 15, 30);
    String token = jwt.refreshToken(7L, "jti-1", 4L);
    var claims = jwt.parse(token);

    assertThat(claims.getSubject()).isEqualTo("7");
    assertThat(claims.getId()).isEqualTo("jti-1");
    assertThat(claims.get("typ", String.class)).isEqualTo("refresh");
    assertThat(JwtService.longClaim(claims, "ver")).isEqualTo(4L);
    assertThat(claims.get("sid")).isNull();
    assertThat(claims.get("roles")).isNull();
    assertThat(claims.get("email")).isNull();
  }

  @Test
  void kratky_klic_odmitne_misto_ticheho_paddovani() {
    assertThatThrownBy(() -> new JwtService("too-short", 15, 30))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("32");
  }

  @Test
  void prazdny_a_chybejici_klic_odmitne() {
    assertThatThrownBy(() -> new JwtService("", 15, 30))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new JwtService(null, 15, 30))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void vychozi_hodnoty_z_repo_odmitne() {
    assertThatThrownBy(() -> new JwtService("dev-only-secret-key-min-32-bytes-long-0123456789", 15, 30))
        .isInstanceOf(IllegalStateException.class);
    assertThatThrownBy(() -> new JwtService("CHANGEME-min-32-bytes-long-random-secret", 15, 30))
        .isInstanceOf(IllegalStateException.class);
  }
}
