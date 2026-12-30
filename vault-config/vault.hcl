# Konfigurace Vaultu pro PosliToDal (dev/school nasazení).
# File storage na /vault/data (named volume v docker-compose) — stav i transit
# klíč přežijí restart kontejneru. TLS je vypnuté jen proto, že to je dev/school;
# produkce by měla běhat s TLS a ideálně auto-unseal (TPM/HSM) místo souboru s klíčem.
# Server běží jako uživatel vault (ne root) — mlock tehdy není dostupný,
# proto disable_mlock (klíče teoreticky mohou skončit ve swapu; na jednohostitelském
# nasazení přijatelný kompromis oproti běhu pod rootem).
disable_mlock = true
storage "file" {
  path = "/vault/data"
}

listener "tcp" {
  address     = "0.0.0.0:8200"
  tls_disable = 1
}

# api_addr se nastavuje přes VAULT_API_ADDR v docker-compose.yml
# (společný anchor *vault-internal-addr s backendovým VAULT_ADDR).