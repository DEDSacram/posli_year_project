#!/bin/sh
# Spustí backend a zajistí AppRole přihlašovací údaje pro Vault.
#
# Pokud VAULT_ROLE_ID / VAULT_SECRET_ID nejsou v environment (proměnné z .env),
# načte je z /vault/secrets/approle.env — tento soubor vytvoří Vault kontejner
# při svém prvním startu (viz vault-config/entrypoint.sh). Backend má tentýž
# named volume `vault-secrets` připojený jen pro čtení.
#
# Díky tomu `docker compose up` na čistém stroji funguje bez ručního
# skriptu a bez ručního zápisu klíčů do .env.
set -e

if [ -z "${VAULT_ROLE_ID:-}" ] || [ -z "${VAULT_SECRET_ID:-}" ]; then
  # Počkej na bootstrap Vaultu (pár vteřin po prvním startu, maximálně 90 s).
  i=0
  while [ "$i" -lt 90 ] && [ ! -f /vault/secrets/approle.env ]; do
    sleep 1
    i=$((i+1))
  done

  if [ -f /vault/secrets/approle.env ]; then
    set -a
    # shellcheck disable=SC1091
    . /vault/secrets/approle.env
    set +a
    echo "[backend] Načteny AppRole credentials z /vault/secrets/approle.env."
  else
    echo "[backend] Varování: /vault/secrets/approle.env neexistuje — zkontrolujte logy Vaultu."
  fi
fi

exec java -jar app.jar "$@"
