package cz.bazar.crypto.envelope;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.nio.file.Files;
import java.nio.file.Path;

import static org.assertj.core.api.Assertions.*;

/** LocalFileKekProvider (DEGRADED fallback): načtení souboru a validace délky. */
class LocalFileKekProviderTest {

  @TempDir
  Path dir;

  @Test
  void readsValidKeyFile() throws Exception {
    Path file = dir.resolve("kek.bin");
    byte[] kek = new byte[32];
    Files.write(file, kek);

    LocalFileKekProvider p = new LocalFileKekProvider(file.toString());

    assertThat(p.name()).contains("DEGRADED");
    assertThat(p.wrap(kek)).isEqualTo(kek); // pseudo-wrap
  }

  @Test
  void wrongLengthFails() throws Exception {
    Path file = dir.resolve("short.bin");
    Files.write(file, new byte[31]);

    assertThatThrownBy(() -> new LocalFileKekProvider(file.toString()))
        .isInstanceOf(IllegalStateException.class)
        .hasMessageContaining("32 bajtů");
  }

  @Test
  void missingFileFails() {
    assertThatThrownBy(() -> new LocalFileKekProvider("/nonexistent/kek.bin"))
        .isInstanceOf(IllegalStateException.class);
  }

  @Test
  void wrapRejectsWrongKeyLength() throws Exception {
    Path file = dir.resolve("kek.bin");
    Files.write(file, new byte[32]);
    LocalFileKekProvider p = new LocalFileKekProvider(file.toString());

    assertThatThrownBy(() -> p.wrap(new byte[16]))
        .isInstanceOf(IllegalArgumentException.class);
  }
}