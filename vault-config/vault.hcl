# Konfigurace Vaultu pro PosliToDal (dev/school nasazení).
# File storage na /vault/data (navigovaná volume v docker-compose) — stav i transit
# klíč přežijí restart kontejneru. TLS je vypnuté jen proto, že to je dev/school;
# produkce by měla běhat s TLS a ideálně auto-unseal (TPM/HSM) místo souboru s klíčem.
storage "file" {
  path = "/vault/data"
}

listener "tcp" {
  address     = "0.0.0.0:8200"
  tls_disable = 1
}

api_addr = "http://vault:8200"