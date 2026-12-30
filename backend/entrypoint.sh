#!/bin/sh
# Spustí backend a zajistí AppRole přihlašovací údaje pro Vault.
#
# Pokud VAULT_ROLE_ID / VAULT_SECRET_ID nejsou v environment (proměnné z .env),
# načte je z /vault/approle/approle.env — tento soubor vytvoří Vault kontejner
# při svém prvním startu (viz vault-config/entrypoint.sh). Backend má samostatný
# named volume `vault-approle` připojený jen pro čtení; root token ani unseal
# klíč se k backendu vůbec nedostanou.
#
# Díky tomu `docker compose up` na čistém stroji funguje bez ručního
# skriptu a bez ručního zápisu klíčů do .env.
set -e

APPROLE_FILE=/vault/approle/approle.env
# Starší umístění (migrace existujících instalací) — Vault entrypoint soubor při startu zkopíruje.
LEGACY_APPROLE_FILE=/vault/secrets/approle.env

if [ -z "${VAULT_ROLE_ID:-}" ] || [ -z "${VAULT_SECRET_ID:-}" ]; then
  # Počkej na bootstrap Vaultu (pár vteřin po prvním startu, maximálně 90 s).
  i=0
  while [ "$i" -lt 90 ] && [ ! -f "$APPROLE_FILE" ] && [ ! -f "$LEGACY_APPROLE_FILE" ]; do
    sleep 1
    i=$((i+1))
  done

  FILE=""
  if [ -f "$APPROLE_FILE" ]; then
    FILE="$APPROLE_FILE"
  elif [ -f "$LEGACY_APPROLE_FILE" ]; then
    FILE="$LEGACY_APPROLE_FILE"
  fi

  if [ -n "$FILE" ]; then
    # Bezpečné parsování KEY=VALUE (ne source — obsah souboru se neprovádí).
    while IFS='=' read -r k v || [ -n "$k" ]; do
      case "$k" in
        VAULT_ROLE_ID|VAULT_SECRET_ID) export "$k=$v" ;;
      esac
    done < "$FILE"
    echo "[backend] Načteny AppRole credentials z $FILE."
  else
    echo "[backend] Varování: approle.env neexistuje — zkontrolujte logy Vaultu."
  fi
fi

exec java -jar app.jar "$@"
