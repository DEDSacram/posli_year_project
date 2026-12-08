package cz.bazar.crypto.envelope;

import lombok.extern.slf4j.Slf4j;

import java.nio.file.Files;
import java.nio.file.Path;

/**
 * DEGRADED fallback pro dev/test: KEK jako soubor s 32 bajty (práva doporučeno
 * 0400, mimo repozitář — viz {@code app.encryption.kek-local-file}).
 *
 * <p>Wrap/unwrap je zde pseudo-šifrování (raw klíč), protože cílem je jen
 * odladit aplikační tok bez Vaultu. Ve „produkčním" běhu se SMÍ použít jen
 * výslovně; standardní cesta je {@link VaultTransitKekProvider}.
 */
@Slf4j
public class LocalFileKekProvider implements KekProvider {
  private static final int KEK_LEN = 32;

  private final byte[] kek;

  public LocalFileKekProvider(String path) {
    try {
      byte[] raw = Files.readAllBytes(Path.of(path));
      if (raw.length != KEK_LEN) {
        throw new IllegalStateException(
            "Soubor KEK (" + path + ") musí mít přesně " + KEK_LEN + " bajtů, je jich " + raw.length + ".");
      }
      this.kek = raw;
    } catch (IllegalStateException e) {
      throw e;
    } catch (Exception e) {
      throw new IllegalStateException("Nelze načíst KEK ze souboru " + path + ".", e);
    }
    log.warn("LocalFileKekProvider AKTIVNÍ — DEGRADED režim, žádný externí KEK. "
        + "Pouze pro dev/test; produkce má HashiCorp Vault (VAULT_ENABLED=true).");
  }

  @Override
  public byte[] wrap(byte[] dek) {
    if (dek.length != KEK_LEN) throw new IllegalArgumentException("DEK musí mít 32 bajtů.");
    return dek.clone(); // pseudo-wrap; cíl je ONLY dev/test
  }

  @Override
  public byte[] unwrap(byte[] wrappedDek) {
    if (wrappedDek.length != KEK_LEN) throw new IllegalArgumentException("Wrapped DEK musí mít 32 bajtů.");
    return wrappedDek.clone();
  }

  @Override
  public byte[] rewrap(byte[] wrappedDek) {
    return unwrap(wrappedDek); // pseudo-režim — rotace smysl nemá
  }

  @Override
  public String name() {
    return "local-file [DEGRADED]";
  }
}