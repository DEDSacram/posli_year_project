# 6 — Nasazení

Cílová sestava běží v Docker Compose: PostgreSQL (ParadeDB), **HashiCorp
Vault** (KEK pro šifrování), backend Spring Boot a web za nginx. Volitelně
se přidá Cloudflare tunel pro veřejný přístup.

## Služby

| Služba | Obraz | Port (host) | Health check |
|---|---|---|---|
| `db` | `paradedb/paradedb:latest` | 5433 | `pg_isready` |
| `vault` | `hashicorp/vault:1.18` | — (vnitřní `vault:8200`) | `vault status` neuzamčen |
| `backend` | build z `backend/` | 8081 | `GET /health` obsahuje `UP` |
| `frontend` | build z `frontend/` | 3000 | hlavní stránka odpovídá |
| `cloudflared` | `cloudflare/cloudflared:latest` | — | — |

Backend startuje až po `db` **i** `vault` (condition: service_healthy), takže
smí být uvnitř spuštěný i při prvním startu na čistém stroji.

## Vault — automatické nastavení při prvním startu

KEK (master klíč šifrování) žije ve Vault Transit a **nikdy neopustí Vault**.
Služba `vault` se při prvním startu **samo** postará o kompletní instalaci
(`vault-config/entrypoint.sh`, vše idempotentní):

1. `operator init` (1 unseal klíč),
2. unseal klíč a root token uloží do named volumu `vault-secrets`
   (mimo repozitář — chrání je oprávnění Dockeru),
3. odomkne server,
4. zaregistruje transit engine a klíč `seller-profile-kek`, policy `app-transit`
   (jen `transit/encrypt|decrypt|rewrap`) a AppRole `poslitodal-app`,
5. zapíše AppRole credentials do `vault-secrets/approle.env` — backend si je
   načte ze sdíleného volumu (`backend/entrypoint.sh`), takže se nic zapisuje
   do `.env`.

Stačí tedy `docker compose up`. Ruční skript se již nepoužívá — klíče
se nezapisují do `.env`, vše řeší entrypointy kontejnerů.

> **Záloha:** unseal klíč uložte mimo repozitář:
> `docker exec bazar-vault cat /vault/secrets/unseal.key`.
> Bez něj se Vault neotevře a zašifrovaná data budou nevratně ztracena.
> Stav Vaultu přežije restart (file storage ve svazku `vault-data`), takže
> `docker compose up` po restartu hostitele stačí — unseal dělá
> `vault-config/entrypoint.sh` z `.env` nebo z `vault-secrets`.

Stav šifrování a migrace zobrazuje `GET /admin/encryption/status` (vyžaduje
administrátora). Ruční migrace legacy dat: `POST /admin/encryption/migrate`.
Rotace DEK: `POST /admin/encryption/rotate-dek`.

## Konfigurace

Všechno se nastavuje přes `.env` (šablona v `.env.example`):

| Proměnná | Výchozí | Popis |
|---|---|---|
| `POSTGRES_USER` / `POSTGRES_PASSWORD` / `POSTGRES_DB` | `bazar` | Přihlášení do DB |
| `POSTGRES_PORT` | `5433` | Hostitelský port DB |
| `BACKEND_PORT` | `8081` | Hostitelský port API |
| `FRONTEND_PORT` | `3000` | Hostitelský port webu |
| `VITE_API_URL` | `http://localhost:8081` | Adresa API **zkompilovaná do buildu webu** |
| `JWT_SECRET` | výchozí jen pro vývoj | ≥ 32 bajtů, používá se k podpisu tokenů |
| `TAX_ENCRYPTION_KEY` | prázdný | base64 32 bajtů — **jen dočasně**, pro přečtení legacy dat při migraci (viz niže) |
| `ADMIN_EMAIL` | `admin@bazar.cz` | E-mail s rolí administrátora |
| `CORS_ORIGINS` | `http://localhost:3000` | Povolené originy (oddělené čárkou) |
| `VAULT_ENABLED` | `true` | `false` + `KEK_LOCAL_FILE` = dočasný lokální KEK (jen dev/test, hlásí DEGRADED) |
| `VAULT_ROLE_ID` / `VAULT_SECRET_ID` | prázdné | AppRole — volitelné; nová instalace je vygeneruje Vault sám a backend je načte z `vault-secrets/approle.env` |
| `VAULT_KEY_NAME` | `seller-profile-kek` | Název transit klíče (KEK) |
| `ENCRYPT_MIGRATE_LEGACY` | `true` | Migrace legacy dat při startu (false = jen stav, bez přepsání) |
| `RATE_LIMIT_ENABLED` | `true` | Vypnutí limitů (jen testy) |
| `RATE_LIMIT_*` | dle tabulky v `02-api.md` | Limity na zápisy |

### Produkční hodnoty

```bash
openssl rand -hex 32      # → JWT_SECRET
```

`TAX_ENCRYPTION_KEY` už **není** hlavní šifrovací klíč — nová data se šifrují
DEK-em z Vaultu (viz „Vault — první nastavení"). Zůstává v konfiguraci jen
dočasně, aby mohla proběhnout migrace existujících řádků; po ověření, že v
DB nezůstávají žádná legacy pole (`GET /admin/encryption/status` →
`legacyFieldsRemaining: 0`), se odebere.

> **Rotace klíčů:** DEK se rotuje přes `POST /admin/encryption/rotate-dek`
> (stará data se čtou dál podle `key_id` ve svém blobu). KEK se rotuje
> nezávisle ve Vaultu (`vault transit rotate`); AppRole k tomu nemá právo.

## Upgradování existující instalace s daty

Pokud už stack běží (máte `pgdata` s daty a `.env` s `TAX_ENCRYPTION_KEY`)
a přebíráte změny s envelope šifrováním, stačí:

```bash
git pull
docker compose up --build -d          # „--build" je povinný — mění se obrazy backendu a frontendu
```

Nový `vault-config/entrypoint.sh` dorazí s pull-em a při startu Vaultu:
- odomkne existující server (unseal klíč z `.env` nebo z `vault-secrets`),
- **doplní chybějící** transit klíč, policy a AppRole — existující klíče
  nepřepisuje,
- vygeneruje `vault-secrets/approle.env`, pokud v `.env` chybí AppRole
  credentials. Pokud ale dříve existovaly hodnoty v `.env`, mají přednost
  a zůstanou v platnosti.

Co se stane **samo při startu backendu** (v DB netřeba nic měnit ručně):

1. **Liquibase** provede `V11` — tabulka `data_encryption_keys`.
2. **Bootstrap DEK-u** — vygeneruje DEK, zabali přes Vault Transit a uloží
   (v logu: `Bootstrap DEK: vložen první aktivní DEK id=1`).
3. **Migrace legacy dat** (`ENCRYPT_MIGRATE_LEGACY=true` je výchozí) — přečte
   existující řádky starým `TAX_ENCRYPTION_KEY`, přefázuje je pod nový DEK
   a zašifruje případné plaintexty (`id_doc`). V logu:
   `Migrace legacy dat dokončena: {migratedFields=N, …}`.

Stávající `pgdata` volume se **nedotkne** — data zůstávají, mění se jen forma
uložení. Migrace je idempotentní, takže i nechtěný restart backendu je v pořádku.

### Ověření po upgradu

```bash
curl -H "Authorization: Bearer $TOKEN" http://localhost:8081/admin/encryption/status
```

Očekávejte `"kekProvider": "vault-transit(seller-profile-kek)"` a
**`"legacyFieldsRemaining": 0`**. Pokud ne:

- `legacyKeyAvailable: false` → chybí `TAX_ENCRYPTION_KEY` v `.env`; doplňte
  a spusťte `POST /admin/encryption/migrate` (nebo restart backendu).
- `unmigratableNoLegacyKey > 0` → stejná příčina; data zůstávají nedotčená
  (nic se jimi neztratilo), jen nesměla být přešifrována.

### Na co si dát pozor

- **Nikdy nespouštějte `docker compose down -v`** před upgradem — smazalo by
  i data (`pgdata`, `vault-data`, `vault-secrets`). Stačí běžný `down`.
- **Zálohujte `VAULT_UNSEAL_KEY`** mimo repo — je to jediné, co nelze přijít
  zpět, pokud se ztratí (`docker exec bazar-vault cat /vault/secrets/unseal.key`).
- Data zašifrovaná **výchozím vývojovým klíčem** (před zavedením
  `TAX_ENCRYPTION_KEY`) se migrují automaticky — `AesGcmService` má fallback.
- `TAX_ENCRYPTION_KEY` po ověření migrace může v `.env` zůstat (i prázdný);
  jeho úplné odstranění z kódu je fáze P5 plánu — až po potvrzení `0` legacy polí.

## První spuštění

```bash
cp .env.example .env                # volitelné — výchozí hodnoty stačí pro vývoj
$EDITOR .env                        # doplňte JWT_SECRET (a případně TAX_ENCRYPTION_KEY pro migraci)
docker compose up --build -d
docker compose ps                   # čekejte na „healthy" (včetně vault)

curl http://localhost:8081/health
# {"status":"UP","db":"UP"}
curl -o /dev/null -w "%{http_code}\n" http://localhost:3000/
# 200
```

Vault se inicializuje a nastaví **sám při prvním startu** — v logu uvidíte
`[vault-entrypoint] Vault inicializován (první spouštění)…` a
`[vault-entrypoint] AppRole 'poslitodal-app' nastavena…`. Klíče se ukládají
do volumu `vault-secrets` a backend si AppRole credentials načte ze sdíleného
volumu — žádný ruční skript ani zápis do `.env` není potřeba.

Při prvním startu backendu se provede bootstrap DEK-u (přes Vault transit)
a migrace legacy dat — v logu uvidíte `Bootstrap DEK: vložen první aktivní
DEK id=1` a `Migrace legacy dat dokončena: {…}`. Kontrola stavu:

```bash
# vyžaduje administrátora:
curl -H "Authorization: Bearer $TOKEN" http://localhost:8081/admin/encryption/status
```

Migrace (Liquibase) se spustí automaticky při startu backendu. Kontrola:

```bash
docker compose exec db psql -U bazar -d bazar -c "select id from databasechangelog;"
```

## Administrátor

První administrátor vznikne při registraci e-mailu z `ADMIN_EMAIL`:

```bash
curl -X POST http://localhost:8081/auth/register \
  -H 'Content-Type: application/json' \
  -d '{"email":"admin@bazar.cz","password":"silne-heslo-123","displayName":"Administrátor","sellerType":"private"}'
```

Pak se přihlaste a otevřete `http://localhost:3000/admin`.

Kromě e-mailu z `ADMIN_EMAIL` lze administrátora kdykoli povýšit přímo
v databázi (užitečné, pokud e-mail už obsadí někdo jiný):

```sql
UPDATE users SET is_admin = TRUE WHERE email = 'vas@email.cz';
```

## Vývoj

### Web

```bash
cd frontend
npm install
npm run dev          # http://localhost:5173
```

Vite načítá API z `VITE_API_URL` (`.env` v kořeni repozitáře).

### Backend

```bash
./backend/mvnw.sh -DskipTests compile        # jen kompilace
./backend/mvnw.sh spring-boot:run            # lokální běh
```

Bez běžícího Postgres v lokálním prostředí nepomůže — buď nechte Compose
spuštěný a směřujte datasource na `localhost:5433`, nebo spusťte celý
stack v Dockeru.

### Android

```bash
cd android
./gradlew :app:installDebug        # na připojené zařízení
./gradlew :app:testDebugUnitTest    # testy
```

Adresa API je defaultně `http://10.0.2.2:8081` (hostitel z pohledu
emulátoru); na fyzickém telefonu ji přepište v aplikaci.

## Cloudflare tunel (volitelné)

Sekce `cloudflared` v `docker-compose.yml` vystavuje web i API přes tunel.
Potřebuje:

1. přihlášení přes `cloudflared tunnel login`,
2. vytvoření tunelu a jeho ID,
3. konfigurace v `cloudflared.yml` (hostname, cesta k JSON credentials).

```bash
docker compose logs cloudflared
```

> Tunel vede veřejný provoz na **http**. Pro produkci ukončete TLS na
> reverzním proxy před tunelem a nastavte `CORS_ORIGINS` na `https` origin.

## Zálohy a obnova

```bash
# Záloha
docker compose exec -T db pg_dump -U bazar -d bazar > bazar-$(date +%F).sql

# Obnova
docker compose exec -T db psql -U bazar -d bazar < bazar-2026-10-05.sql
```

Zálohujte **i unseal klíč Vaultu** (`docker exec bazar-vault cat
/vault/secrets/unseal.key` — uložený v named volumu `vault-secrets`, mimo
repo; u starších instalací může být i jako `VAULT_UNSEAL_KEY` v `.env`) —
bez něj se Vault neotevře a zašifrovaná data zůstanou nevratně ztracena.
`TAX_ENCRYPTION_KEY` zálohujte jen po dobu, po kterou slouží k čtení
legacy dat při migraci.

## Řešení problémů

| Projev | Příčina a řešení |
|---|---|
| Vault `unhealthy` | Je zamčený — zkontrolujte `docker compose logs vault` (chyba unseal klíče?) a `docker exec bazar-vault cat /vault/secrets/unseal.key` |
| Backend čeká na `approle.env` / hlásí chybějící Vault credentials | Vault se nepostavil — viz logy `docker compose logs vault`; bootstrap selže jen bez root tokenu (ztratila se `vault-secrets/root-token` i `VAULT_ROOT_TOKEN`) |
| Backend startuje v DEGRADED | Vault nedostupný a `KEK_LOCAL_FILE` není nastaven → doplňte AppRole credentials nebo pusťte Vault |
| `/admin/encryption/status` hlásí `unmigratableNoLegacyKey > 0` | Chybí `TAX_ENCRYPTION_KEY` — doplňte do `.env` a spusťte `POST /admin/encryption/migrate` |
| Dešifrace hlásí chybu u konkrétního pole | Blob poškozený nebo DEK ztracen — pole zůstává nečitelné, hlásí se hluboko (žádný tichý fallback) |
| Backend nenastartuje, hlásí chybějící proměnné | Doplňte je v `.env` (viz tabulka výše) |
| `/health` vrací `db: DOWN` | DB se ještě migruje — chvíli počkejte a zkontrolujte `docker compose logs db` |
| Web volá API, ale CORS hlásí chybu | Nastavte `CORS_ORIGINS` na skutečný origin webu |
| Přihlášení vrací 401 po chvíli | Access token platí 15 min; klient ho sám obnoví. Při trvalém problému zkontrolujte shodu `JWT_SECRET` mezi restarty |
| Frontend 404 na podstránkách | nginx vrací `index.html` (`try_files`) — viz `frontend/nginx.conf` |
| Změna `VITE_API_URL` se neprojeví | Proměnná se zapisuje do buildu; nutný `docker compose build frontend` |
| Registrace hlásí limit | Zapnutý rate limit 5/min na IP — normální chování, chvíli počkejte |
| `docker compose up` stahuje obraz znovu | Řešení je v `.env` (např. prázdné heslo k DB) |
| Gradle: nepodporovaná verze Javy | Gradle 8.10 potřebuje JDK 17 |