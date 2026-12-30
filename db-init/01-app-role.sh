#!/bin/sh
# Při inicializaci prázdného pgdata zavolá společný idempotentní SQL skript.
set -e
: "${APP_DB_PASSWORD:?APP_DB_PASSWORD must be set}"
psql -v ON_ERROR_STOP=1 --username "$POSTGRES_USER" --dbname "$POSTGRES_DB" \
  -v app_pw="$APP_DB_PASSWORD" -f /bazar-init/ensure-app-role.sql
