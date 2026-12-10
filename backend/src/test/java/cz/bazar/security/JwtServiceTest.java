package cz.bazar.security;

import org.junit.jupiter.api.Test;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** Tajné klíče: slabé/výchozí hodnoty musí start aplikace odmítnout. */
class JwtServiceTest {

  private static final String GOOD = "test-secret-key-at-least-32-bytes-long!!";

  @Test
  void dostatecne_dlouhy_tajny_klic_prijme() {
    JwtService jwt = new JwtService(GOOD, 15, 30);
    String token = jwt.accessToken(7L, "a@b.cz", true);
    var claims = jwt.parse(token);
    assertThat(claims.getSubject()).isEqualTo("7");
    assertThat(claims.get("typ", String.class)).isEqualTo("access");
    assertThat(claims.get("admin", Boolean.class)).isTrue();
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
