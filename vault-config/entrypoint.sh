#!/bin/sh
# Spustí Vault server a při prvním startu samo provede kompletní bootstrap:
#   1) počká na API a pokud není inicializovaný → operator init (1 unseal klíč),
#   2) uloží unseal klíč do /vault/secrets (named volume, přežije restart),
#   3) odomkne server,
#   4) idempotentně nastaví transit engine + KEK (VAULT_KEY_NAME,
#      výchozí "seller-profile-kek"), policy "app-transit" a AppRole "poslitodal-app",
#   5) zapíše AppRole přihlašovací údaje do /vault/approle/approle.env
#      (samostatný volume sdílený jen s backendem — viz backend/entrypoint.sh).
#      Dočasný root token z init po dokončení bootstrapu odvolá.
#
# Díky tomu stačí `docker compose up` i na čistém stroji — žádný ruční
# skript není potřeba, klíče se nezapisují do .env.
#
# Vše je idempotentní: existující stav (init, klíče, AppRole) se nepřepisuje,
# krok se provede jen pokud chybí. Selhání bootstrapu se hlásí do logu, ale
# server stále poběží — viditelně pak selže backend (fail-fast).
set -e

SECRETS_DIR=/vault/secrets
INIT_FILE="$SECRETS_DIR/.init.out"

log() {
  echo "[vault-entrypoint] $*"
}

# Datový adresář patří uživateli vault (server běží bez oprávnění roota);
# chown je idempotentní a migruje i objemy z dřívějších běhů pod rootem.
mkdir -p /vault/data /vault/secrets /vault/approle
if [ "$(id -u)" = "0" ] && command -v su-exec >/dev/null 2>&1; then
  chown -R vault:vault /vault/data 2>/dev/null || true
  su-exec vault vault server -config=/vault/config/vault.hcl &
else
  vault server -config=/vault/config/vault.hcl &
fi
SERVER_PID=$!

is_sealed() {
  vault status -format=json 2>/dev/null | grep -qE '"sealed"[[:space:]]*:[[:space:]]*true'
}

# ---- 1) počkej na API a inicializuj ----------------------------------------
# `vault status` u neinitializovaného serveru vrací chybu, proto loop testuje
# přímo `operator init`: uspěje jen tehdy, když je server připraven a ještě
# není inicializovaný. Pokud už je inicializovaný, hláškou "already initialized"
# z loopu vyjdeme.
INITIALIZED=false
ROOT_FROM_INIT=false
i=0
while [ "$i" -lt 90 ]; do
  if vault operator init -key-shares=1 -key-threshold=1 >"$INIT_FILE" 2>&1; then
    INITIALIZED=true
    break
  fi
  if grep -qi 'already initialized' "$INIT_FILE" 2>/dev/null; then
    break
  fi
  sleep 1
  i=$((i+1))
done

# Server se může ještě rozjíždět i po odpovědi "already initialized" — počkej,
# až API skutečně odpovídá stavem. Poznání: i u zamčeného serveru `vault status`
# vrací nenulový exit code, ale JSON s "sealed" vypíše — proto se testuje
# výstup (grep), ne exit code (stejně jako healthcheck v docker-compose).
j=0
while [ "$j" -lt 30 ] && ! vault status -format=json 2>/dev/null | grep -q '"sealed"'; do
  sleep 1
  j=$((j+1))
done

if [ "$INITIALIZED" = true ]; then
  ROOT_FROM_INIT=true
  UNSEAL=$(grep 'Unseal Key 1' "$INIT_FILE" | awk '{print $NF}')
  ROOT=$(grep 'Root Token' "$INIT_FILE" | awk '{print $NF}')
  # init.txt pro kontrolu/zálohu; kořeny klíčů do samostatných souborů
  mv "$INIT_FILE" "$SECRETS_DIR/init.txt"
  chmod 600 "$SECRETS_DIR/init.txt"
  printf '%s\n' "$UNSEAL" >"$SECRETS_DIR/unseal.key"
  printf '%s\n' "$ROOT" >"$SECRETS_DIR/root-token"
  chmod 600 "$SECRETS_DIR/unseal.key" "$SECRETS_DIR/root-token"
  log "Vault inicializován (první spouštění). Unseal klíč: $SECRETS_DIR/unseal.key"
else
  rm -f "$INIT_FILE"
  if vault status -format=json 2>/dev/null | grep -q '"sealed"'; then
    log "Vault už je inicializovaný."
  else
    log "CHYBA: Vault se nepodařilo inicializovat ani spustit (90 pokusů)."
  fi
fi

# ---- 2) odomknutí -----------------------------------------------------------
# Unseal klíč: soubor má přednost — buď ho tento boot zapsal při init, nebo z
# něj dříve persistoval .env, takže je vždy aktuální. Proměnná z .env je jen
# fallback pro první start nové verze na existující instalaci.
KEY=""
if [ -f "$SECRETS_DIR/unseal.key" ]; then
  KEY=$(cat "$SECRETS_DIR/unseal.key")
fi
if [ -z "$KEY" ]; then
  KEY="${VAULT_UNSEAL_KEY:-}"
fi

if [ -n "$KEY" ]; then
  if is_sealed; then
    if vault operator unseal "$KEY" >/dev/null 2>&1; then
      log "Vault odemčen."
    else
      log "CHYBA: odomčení selhalo (špatný klíč?). Server zůstává zamčený."
    fi
  fi
  # Pokud klíč přišel z environment (existující .env) a v síti chybí → uložit,
  # aby další starty fungovaly i bez .env.
  if [ ! -f "$SECRETS_DIR/unseal.key" ]; then
    printf '%s\n' "$KEY" >"$SECRETS_DIR/unseal.key"
    chmod 600 "$SECRETS_DIR/unseal.key"
    log "Unseal klíč uložen do $SECRETS_DIR/unseal.key"
  fi
else
  log "Varování: žádný unseal klíč (VAULT_UNSEAL_KEY ani $SECRETS_DIR/unseal.key)."
fi

# ---- 3) bootstrap transit klíče + AppRole (jen kdy je odomčeno a root token) --
# Root token: soubor root-token → proměnná z .env → init.txt (starší instalace
# ho ukládaly jen v init.txt).
ROOT=""
if [ -f "$SECRETS_DIR/root-token" ]; then
  ROOT=$(cat "$SECRETS_DIR/root-token")
elif [ -n "${VAULT_ROOT_TOKEN:-}" ]; then
  ROOT="$VAULT_ROOT_TOKEN"
elif [ -f "$SECRETS_DIR/init.txt" ]; then
  ROOT=$(grep 'Root Token' "$SECRETS_DIR/init.txt" | awk '{print $NF}')
fi

if ! is_sealed && [ -n "$ROOT" ]; then
  export VAULT_TOKEN="$ROOT"

  # Název transit klíče musí odpovídat VAULT_KEY_NAME backendu (application.yml);
  # výchozí hodnota je stejná jako fallback v backendu.
  KEY_NAME="${VAULT_KEY_NAME:-seller-profile-kek}"
  case "$KEY_NAME" in
    ""|*[!A-Za-z0-9_-]*)
      log "CHYBA: neplatný VAULT_KEY_NAME '$KEY_NAME' (povoleno jen A-Z, a-z, 0-9, _, -)."
      exit 1
      ;;
  esac

  # transit engine + KEK (příkazy idempotentní — existující se přeskočí)
  vault secrets enable transit >/dev/null 2>&1 || true
  vault write -f "transit/keys/$KEY_NAME" type=aes256-gcm96 >/dev/null 2>&1 || true
  # Roční automatická rotace KEK ve Vaultu (staré verze dál dešifrují staré wrapped DEK).
  vault write "transit/keys/$KEY_NAME/config" auto_rotate_period=8760h >/dev/null 2>&1 || true

  # policy omezená jen na šifrování/decrypt/rewrap (app nesmí spravovat klíče)
  vault policy write app-transit - <<POLICY >/dev/null 2>&1 || true
path "transit/encrypt/$KEY_NAME" { capabilities = ["update"] }
path "transit/decrypt/$KEY_NAME" { capabilities = ["update"] }
POLICY

  vault auth enable approle >/dev/null 2>&1 || true
  # secret_id_ttl 8760 h (1 rok): dlouhá životnost, ale ne nekonečná — rotace viz README.
  vault write auth/approle/role/poslitodal-app \
    token_policies=app-transit token_ttl=1h token_max_ttl=4h secret_id_ttl=8760h >/dev/null 2>&1 || true

  # Přihlašovací údaje backendu — generují se jen poprvé (dále se nepřepisují,
  # aby staré secret-id z .env platila dál). Pozor: CLI -format=json tiskne
  # JSON s mezerami, takže pattern musí být od mezer tolerantní.
  # Migrace ze starého umístění (vault-secrets) do samostatného volume pro backend.
  if [ ! -f "/vault/approle/approle.env" ] && [ -f "$SECRETS_DIR/approle.env" ]; then
    cp "$SECRETS_DIR/approle.env" "/vault/approle/approle.env" && chmod 644 "/vault/approle/approle.env" \
      && log "AppRole credentials zkopírovány do /vault/approle (samostatný volume)."
  fi
  if [ ! -f "/vault/approle/approle.env" ]; then
    ROLE_ID=$(vault read -format=json auth/approle/role/poslitodal-app/role-id 2>/dev/null \
      | sed -n 's/.*"role_id"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p')
    SECRET_ID=$(vault write -f -format=json auth/approle/role/poslitodal-app/secret-id 2>/dev/null \
      | sed -n 's/.*"secret_id"[[:space:]]*:[[:space:]]*"\([^"]*\)".*/\1/p')
    if [ -n "$ROLE_ID" ] && [ -n "$SECRET_ID" ]; then
      printf 'VAULT_ROLE_ID=%s\nVAULT_SECRET_ID=%s\n' "$ROLE_ID" "$SECRET_ID" \
        >"/vault/approle/approle.env"
      chmod 644 "/vault/approle/approle.env"
      log "AppRole 'poslitodal-app' nastavena; credentials: /vault/approle/approle.env"
    else
      log "CHYBA: AppRole credentials se nepodařilo vygenerovat."
    fi
  fi

  # Dočasný root token z prvotního init už po bootstrapu není potřeba — odvolat ho.
  # Nouzový nový root token lze kdykoli vygenerovat přes `vault operator generate-root`.
  if [ "$ROOT_FROM_INIT" = "true" ]; then
    if vault token revoke "$ROOT" >/dev/null 2>&1; then
      rm -f "$SECRETS_DIR/root-token"
      log "Dočasný root token po bootstrapu odvolán."
    fi
  fi
elif ! is_sealed; then
  log "Varování: root token nedostupný (VAULT_ROOT_TOKEN / $SECRETS_DIR/root-token)."
  log "         AppRole nelze nastavit — backend bez ní selže."
fi

unset VAULT_TOKEN

wait $SERVER_PID
