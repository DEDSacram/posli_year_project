package cz.bazar.crypto.envelope;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.mock.env.MockEnvironment;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/** DEGRADED lokální KEK smí běžet jen mimo produkční profil. */
class KekConfigTest {

  private final KekConfig config = new KekConfig();

  @Test
  void prodProfileRefusesLocalFileKek(@TempDir Path dir) throws Exception {
    Path kekFile = dir.resolve("kek.bin");
    Files.write(kekFile, new byte[32]);
    MockEnvironment env = new MockEnvironment();
    env.setActiveProfiles("prod");

    assertThatThrownBy(() -> config.kekProvider(env, false, "", "seller-profile-kek", "", "",
        kekFile.toString()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("produkčním profilu");
  }

  @Test
  void devProfileAllowsLocalFileKek(@TempDir Path dir) throws Exception {
    Path kekFile = dir.resolve("kek.bin");
    Files.write(kekFile, new byte[32]);
    MockEnvironment env = new MockEnvironment();

    var provider = config.kekProvider(env, false, "", "seller-profile-kek", "", "",
        kekFile.toString());

    assertThat(provider).isInstanceOf(LocalFileKekProvider.class);
    assertThat(provider.name()).contains("DEGRADED");
  }
}
