<p align="center">
  <img src="img/logo.png" alt="PosliToDal logo" width="320">
</p>

# PosliToDal

A peer-to-peer second-hand marketplace for the Czech market. One Spring Boot
REST API serves both a responsive React web app and a native Android app.
Users can list items, search by text, category, price and distance, chat,
negotiate offers, reserve and complete sales, and review each other. The
platform also includes moderation, trader verification, consumer withdrawal
rights, GDPR tooling and DAC7 tax reporting.

## Screenshots

| Web | Android |
|---|---|
| ![Home](app_image/web_01_home.png) | ![Home](app_image/android_01_home.png) |
| ![Listing detail](app_image/web_04_detail.png) | ![Listing detail](app_image/android_04_detail.png) |
| ![Chat](app_image/web_07_chat.png) | ![Chat](app_image/android_07_chat.png) |
| ![Deals](app_image/web_08_deals.png) | ![Deals](app_image/android_08_deals.png) |

## Features

- **Catalog & search** — create listings with up to 10 photos, full-text BM25
  search with partial-word fallback, category/price/distance filters, map view,
  keyset pagination and listing suggestions.
- **Accounts & profiles** — private and trader accounts, public profiles,
  ratings, earned trust badges, saved favorites and price-drop notifications.
- **Chat, offers & reservations** — real-time 1:1 chat per listing (WebSocket),
  structured price offers, seller confirmation, reservation lifecycle with
  expiry, and seller assignment to a chosen buyer.
- **Transactions & reviews** — completion into a sale record, two-way reviews,
  seller responses, dispute resolution, and 14-day consumer withdrawal for
  purchases from verified traders.
- **Moderation & administration** — report queue with content previews, chat
  takedown, review disputes, trader document verification, role-based admin
  sections, append-only audit log and account block/restriction controls.
- **Privacy & compliance** — AES-256-GCM envelope encryption with keys wrapped
  by HashiCorp Vault Transit, encrypted e-mails with HMAC blind index, encrypted
  KYC documents, GDPR export/erasure/restriction/consents, retention jobs and
  encrypted DAC7 archive with CSV/XML exports.
- **Clients** — shared REST API and validation rules across web and Android,
  secure token storage/refresh, offline-friendly local favorites/drafts, and a
  Czech-localized UI.

## Tech stack

| Layer | Technology |
|---|---|
| Backend | Java 17, Spring Boot 3.2, Spring Security, Spring Data JPA, Liquibase, WebSocket, Actuator |
| Database | PostgreSQL 18 via ParadeDB image (`pg_search` BM25, `cube`/`earthdistance`) |
| Cache / revocation | Redis 7.4 (AOF, noeviction) for short-lived token revocation keys |
| Key management | HashiCorp Vault 1.18 Transit (AppRole, DEK/KEK envelope encryption) |
| Web frontend | React 19, TypeScript 5, Vite 8, React Router 7, Tailwind CSS 3, Leaflet |
| Android | Kotlin 2, Retrofit 2 + OkHttp 4, Gson, EncryptedSharedPreferences, osmdroid |
| Tests | JUnit 5 + Mockito, Testcontainers, Vitest + Testing Library, JUnit 4 + MockWebServer, Espresso |
| Runtime | Docker Compose (nginx-unprivileged, optional Cloudflare tunnel) |

For a detailed technical breakdown see **[ARCHITECTURE.md](ARCHITECTURE.md)**.

## Project structure

```
backend/        Spring Boot REST API, Liquibase migrations, unit + IT tests
frontend/       React/Vite SPA, nginx config, Vitest tests
android/        Native Android app (Kotlin), unit + Espresso tests
db-init/        Runtime DB role (bazar_app) bootstrap SQL
vault-config/   Vault config and automatic init/unseal/AppRole bootstrap
app_image/      Web and Android screenshots
img/            Logos and screenshots
docker-compose.yml
cloudflared.yml Optional tunnel ingress
.env.example    Environment template
```

## Quick start (Docker Compose)

### Prerequisites

- Docker Engine with Compose v2
- Linux/macOS shell (for `openssl` helper commands; any shell works for Compose)

### 1. Configure `.env`

```bash
cp .env.example .env
```

Fill the required values in `.env`:

```env
POSTGRES_PASSWORD=change-me-strong-db-owner-password
POSTGRES_DB=bazar
POSTGRES_USER=bazar
APP_DB_PASSWORD=change-me-strong-app-password

# At least 32 bytes; e.g. openssl rand -hex 32
JWT_SECRET=change-me-min-32-bytes-long-random-secret
# Format: "1:<base64 32-byte key>"; e.g. printf '1:'; openssl rand -base64 32
EMAIL_BLIND_INDEX_KEYS=1:change-me-base64-32-byte-key
REDIS_PASSWORD=change-me-strong-redis-password
```

`POSTGRES_PASSWORD`, `APP_DB_PASSWORD`, `JWT_SECRET`, `EMAIL_BLIND_INDEX_KEYS`
and `REDIS_PASSWORD` are mandatory; Compose refuses to start without them.
The database owner (`POSTGRES_USER`) runs Liquibase migrations while the
application uses the non-owner `bazar_app` role created automatically by
`db-role-init`.

### 2. Start the stack

```bash
docker compose up --build -d
docker compose ps
```

Wait until services are healthy. Vault initializes itself on first start
(init, unseal, Transit key, least-privilege AppRole), and the backend
exchanges only AppRole credentials through the shared `vault-approle` volume.
No manual Vault script is required.

### 3. Verify

```bash
curl http://localhost:8081/health
# {"status":"UP","db":"UP","redis":"UP"}

curl -o /dev/null -w "%{http_code}\n" http://localhost:3000/
# 200
```

- Web app: <http://localhost:3000>
- API: <http://localhost:8081>
- API and web ports are published only on loopback (`127.0.0.1`).

### 4. Create the first administrator

Registration always creates a regular user with no roles. Assign the first
`ADMIN` role manually (the legacy plaintext `email` column is cleared, so use
the numeric id or display name):

```sql
-- after registering an account, find it by display name or id
INSERT INTO user_roles (user_id, role)
SELECT id, 'ADMIN' FROM users WHERE display_name = 'Your Name';
```

Then sign out and sign in again (or do a fresh login). Subsequent roles are
managed through the admin API/UI by an existing `ADMIN`. Available roles are
`ADMIN`, `SUPPORT` (moderation, disputes, user blocking), `COMPLIANCE`
(trader verification, audit, GDPR restriction) and `FINANCE` (DAC7). A single
account can hold multiple roles.

### Important: back up Vault keys

The Vault unseal key and Transit state are required to read encrypted tax,
KYC and DAC7 data. Back up the contents of the `vault-data` and
`vault-secrets` volumes together, offline and encrypted:

```bash
docker exec bazar-vault cat /vault/secrets/unseal.key
```

Losing these makes encrypted data permanently unreadable. Never run
`docker compose down -v` on an installation with data you want to keep.

## Configuration

Common `.env` options:

| Variable | Default | Description |
|---|---|---|
| `POSTGRES_USER` / `POSTGRES_DB` | `bazar` | DB owner and database name |
| `POSTGRES_PASSWORD` | required | DB owner password (migrations) |
| `APP_DB_PASSWORD` | required | runtime `bazar_app` password |
| `REDIS_PASSWORD` | required | Redis password |
| `JWT_SECRET` | required | ≥32-byte JWT signing secret |
| `EMAIL_BLIND_INDEX_KEYS` | required | versioned HMAC keys for blind index |
| `BACKEND_PORT` | `8081` | host loopback port for API |
| `FRONTEND_PORT` | `3000` | host loopback port for web |
| `VITE_API_URL` | `/api` | API base compiled into web build; `/api` uses nginx proxy |
| `CORS_ORIGINS` | `http://localhost:3000,http://127.0.0.1:3000` | allowed browser origins |
| `RETENTION_DAC7_YEARS` | `10` | DAC7 archive retention |
| `RETENTION_SALE_CONTENT_DAYS` | `90` | post-sale image/chat cleanup |
| `VAULT_ENABLED` | `true` | use Vault Transit KEK |
| `VAULT_KEY_NAME` | `seller-profile-kek` | Transit key name |
| `WS_REVALIDATE_INTERVAL_MS` | `30000` | WebSocket revocation sweep |
| `WS_MAX_SESSION_IDLE_MS` | `7200000` | WebSocket idle timeout |
| `WS_MAX_TEXT_MESSAGE_BUFFER` | `16384` | max WebSocket text frame |
| `CLOUDFLARED_CRED_FILE` | `.cloudflared-creds.json` | tunnel credentials path |

`VAULT_ROLE_ID`/`VAULT_SECRET_ID`, `VAULT_UNSEAL_KEY` and `VAULT_ROOT_TOKEN`
are optional overrides for migrating existing installations; fresh installations
do not need them. For local tests without Vault, `VAULT_ENABLED=false` plus
`KEK_LOCAL_FILE=/path/to/32byte.key` enables a degraded local KEK, but it is
refused under the `prod` profile. All backend properties, limits and internals
are documented in [ARCHITECTURE.md](ARCHITECTURE.md).

## Local development

### Web frontend

Requires Node.js 22+.

```bash
cd frontend
npm install
npm run dev          # http://localhost:5173, proxies /api to http://localhost:8081
```

Useful scripts:

```bash
npm run typecheck    # tsc --noEmit style check
npm run build        # typecheck + production build to dist/
npm run lint         # oxlint
npm run preview      # preview production build
npm test             # Vitest unit/component tests
```

To point dev proxy at another backend, set `VITE_API_URL` in `frontend/.env`
(for example `http://localhost:8081`). In production the web app calls `/api`
on the same origin and nginx proxies to the backend.

### Android

Requires JDK 17, Android SDK 35 and `android/local.properties` containing
`sdk.dir=/path/to/Android/sdk` (or open the `android/` folder in Android Studio).

```bash
cd android
./gradlew :app:assembleDebug               # debug APK
./gradlew :app:installDebug                # install on connected device/emulator
./gradlew :app:testDebugUnitTest           # JVM unit tests
./gradlew :app:connectedDebugAndroidTest   # Espresso UI tests (emulator/device)
```

Release builds are minified/shrunk; signing is enabled only when
`KEYSTORE_PATH`, `KEYSTORE_PASSWORD`, `KEY_ALIAS` and `KEY_PASSWORD` are set in
the environment. The default API address is `http://10.0.2.2:8081` (host
machine from the Android emulator). Change it in the app under
*More → Server URL*; release builds reject cleartext HTTP except
loopback/emulator.

### Backend

The backend is normally run through Compose because it needs PostgreSQL with
ParadeDB extensions, Redis and Vault. `backend/mvnw.sh` runs Maven inside a
pinned Maven container (no local Maven required):

```bash
./backend/mvnw.sh test      # unit tests
./backend/mvnw.sh verify    # unit + Testcontainers integration tests (needs Docker)
```

For IDE/development runs, point `SPRING_DATASOURCE_*`,
`SPRING_DATA_REDIS_*`, `JWT_SECRET`, `EMAIL_BLIND_INDEX_KEYS` and Vault
properties at reachable services; default local JDBC URL is
`jdbc:postgresql://localhost:5433/bazar`.

## Testing summary

```bash
./backend/mvnw.sh test                          # backend unit tests
./backend/mvnw.sh verify                        # + integration tests (Testcontainers)
cd frontend && npm test && npm run build        # frontend tests + typecheck/build
cd android && ./gradlew :app:testDebugUnitTest  # Android unit tests
cd android && ./gradlew :app:connectedDebugAndroidTest  # Android UI tests
```

Backend and frontend suites cover security, token rotation/revocation, ownership
and role checks, reservation/transaction races, DAC7 thresholds/exports, GDPR
flows, image validation, search pagination and realtime behavior. Integration
tests start a real ParadeDB/PostgreSQL container and exercise the API over HTTP.

## API in brief

- Base URL locally: `http://localhost:8081` (web uses `/api` via nginx proxy).
- Authentication: `Authorization: Bearer <accessToken>`; access token lasts
  15 minutes, refresh token 30 days and rotates on every refresh. Web keeps the
  refresh token in an httpOnly cookie; Android uses encrypted storage.
- Errors: `{ "code": "MACHINE_CODE", "messageCs": "Czech user-facing message" }`.
- Pagination: `{ "data": [...], "nextCursor": "..." }`; cursor keyset ordering
  is used for listings and search.
- Health: `GET /health` → status of API, DB and Redis (public).
- Full endpoint map, entity schema, crypto design, realtime protocol and
  business flows: see [ARCHITECTURE.md](ARCHITECTURE.md).

## Roles and access

| Capability | Guest | User | Support | Compliance | Finance | Admin |
|---|---:|:---:|:---:|:---:|:---:|:---:|
| Browse/search listings | ✓ | ✓ | ✓ | ✓ | ✓ | ✓ |
| Create listings, chat, reserve, review | — | ✓ | ✓ | ✓ | ✓ | ✓ |
| Trader verification queue & doc view | — | — | — | ✓ | — | — |
| Review disputes & report moderation | — | — | ✓ | — | — | — |
| User blocking / account restrictions | — | — | block | restriction | — | block |
| Audit log | — | — | — | ✓ | — | — |
| DAC7 summaries/exports | — | — | — | — | ✓ | — |
| Roles & encryption management | — | — | — | — | — | ✓ |

Role changes revoke the affected user's sessions immediately.

## Optional Cloudflare tunnel

`cloudflared` is behind the `tunnel` Compose profile. Provide a tunnel
credentials JSON via `CLOUDFLARED_CRED_FILE` in `.env`, adjust hostnames in
`cloudflared.yml`, then:

```bash
docker compose --profile tunnel up -d cloudflared
```

The web app's `/api` proxy works through the tunnel without rebuilding, since
the frontend calls relative `/api` by default.

## Troubleshooting

| Symptom | Likely cause / fix |
|---|---|
| Compose exits immediately with missing variable | Fill required values in `.env` (`POSTGRES_PASSWORD`, `APP_DB_PASSWORD`, `REDIS_PASSWORD`, `JWT_SECRET`, `EMAIL_BLIND_INDEX_KEYS`) |
| Backend waits / auth failures after startup | Vault not healthy or `approle.env` not ready — check `docker compose logs vault backend` |
| `GET /health` returns 503 | DB or Redis unavailable — check `docker compose ps` and logs |
| Vault unhealthy/unsealed after host restart | Unseal key missing or volume lost — check `docker logs bazar-vault` and restore `vault-secrets`/`vault-data` |
| `401` after role change/password change | Expected: old tokens are revoked; sign in again |
| Web calls API but CORS error | Add the actual browser origin to `CORS_ORIGINS` |
| Frontend route 404 behind proxy | Ensure requests go to nginx (SPA fallback), not the backend directly |
| Android build fails on Java version | Use JDK 17 with Gradle 8.10 |
| Android cannot reach local API | Emulator uses `http://10.0.2.2:8081`; physical device needs reachable HTTPS/LAN URL in app settings |

## Documentation

- **[ARCHITECTURE.md](ARCHITECTURE.md)** — complete system architecture:
  backend layers, REST endpoints, database schema and migrations, encryption
  design, realtime protocol, business flows, frontend/Android internals,
  testing and operations.
