package cz.bazar.crypto.envelope;

/**
 * Poskytovatel master klíče (KEK). KEK nikdy neopustí svůj úložný prostor
 * (Vault Transit / HSM) — aplikace smí jen volat {@link #wrap} a {@link #unwrap}.
 * Plaintext KEK se do aplikace nikdy nedostane. (KEK rotace se provádí ve Vaultu.)
 */
public interface KekProvider {
  /** Zabali DEK master klíčem → wrapped_dek (do DB se ukládá ZABALENÝ, ne plaintext). */
  byte[] wrap(byte[] dek);

  /** Obalí wrapped_dek zpět → plaintext DEK (jen do paměti, NIKDY do DB/logů). */
  byte[] unwrap(byte[] wrappedDek);

  /** Identifikace pro health/status („vault-transit" / „local-file [DEGRADED]"). */
  String name();
}