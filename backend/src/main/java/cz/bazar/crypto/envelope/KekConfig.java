package cz.bazar.crypto.envelope;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.env.Environment;

/**
 * Výběr poskytovatele KEK.
 *
 * <p>Výchozí i doporučovaná cesta je {@link VaultTransitKekProvider}
 * ({@code VAULT_ENABLED=true}) — KEK žije ve Vaultu a aplikace ho nevidí.
 * {@link LocalFileKekProvider} je DEGRADED fallback, který se aktivuje jen
 * výslovně (Vault vypnutý + {@code KEK_LOCAL_FILE} nastaven) — pro dev/test.
 * Pokud není splněno ani jedno, start aplikace SELŽE (fail-fast, žádný tichý fallback).
 */
@Configuration
public class KekConfig {

  @Bean
  public KekProvider kekProvider(
      Environment env,
      @Value("${app.encryption.vault-enabled:true}") boolean vaultEnabled,
      @Value("${app.encryption.vault-addr:}") String vaultAddr,
      @Value("${app.encryption.vault-key-name:seller-profile-kek}") String keyName,
      @Value("${app.encryption.vault-role-id:}") String roleId,
      @Value("${app.encryption.vault-secret-id:}") String secretId,
      @Value("${app.encryption.kek-local-file:}") String localFile) {
    if (vaultEnabled) {
      return new VaultTransitKekProvider(vaultAddr, keyName, roleId, secretId);
    }
    if (env != null && env.matchesProfiles("prod")) {
      throw new IllegalStateException(
          "DEGRADED lokální KEK (KEK_LOCAL_FILE) je v produkčním profilu zakázaný — "
          + "zapněte Vault (VAULT_ENABLED=true).");
    }
    if (localFile == null || localFile.isBlank()) {
      throw new IllegalStateException(
          "Šifrování citlivých dat není možné: Vault je vypnutý (VAULT_ENABLED=false) "
          + "a nebyl zadán KEK_LOCAL_FILE (soubor s 32B klíčem). Prod běh musí mít Vault.");
    }
    return new LocalFileKekProvider(localFile);
  }
}