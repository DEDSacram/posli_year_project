# Architecture — PosliToDal (C2C marketplace)

This document describes how the system is actually built and wired at the
current revision of the repository. It is the technical reference for the
backend, web client, Android client, database, cryptography, realtime layer,
and deployment. For setup steps and a quick overview see [README.md](README.md).

## 1. System context

PosliToDal is a Czech peer-to-peer second-hand marketplace with three clients
sharing one REST API:

- **Spring Boot backend** (`backend/`) — single source of truth for data,
  authorization, business rules, moderation, GDPR and DAC7 reporting.
- **React web client** (`frontend/`) — served as a static bundle behind nginx,
  talking to the backend through the same-origin `/api` proxy and `/api/ws`.
- **Native Android client** (`android/`) — Kotlin/Retrofit client mirroring the
  web feature set against the same API.
- **PostgreSQL/ParadeDB**, **Redis**, and **HashiCorp Vault** support services.

```mermaid
flowchart LR
  Web[Browser / React SPA] -->|HTTP /api| Nginx[frontend nginx]
  Web <-->|WebSocket /api/ws| Nginx
  Nginx -->|proxy| API[Spring Boot API]
  Nginx -->|static| Dist[built web bundle]

  Android[Android app] -->|REST + WebSocket| API

  API -->|JDBC / Liquibase| DB[(PostgreSQL + pg_search + earthdistance)]
  API -->|token revocation| Redis[(Redis)]
  API -->|transit encrypt/decrypt| Vault[(HashiCorp Vault)]
  API -.->|HTTPS geocoding| Nominatim[OpenStreetMap Nominatim]

  Cloudflare[Optional Cloudflare tunnel] -.-> Nginx
  Cloudflare -.-> API
```

Key architectural rules:

1. **The server is authoritative.** Ownership, roles, moderator decisions,
   seller-type snapshots, DAC7 thresholds, reservation state transitions and
   withdrawal rights are all enforced in backend services, never trusted from a
   client.
2. **Clients are thin.** Web and Android render the same API contract and show
   Czech `messageCs` errors from the server. Both implement matching client-side
   validation and token refresh behavior for UX/offline reasons only.
3. **Sensitive data is encrypted in the database.** Tax profile fields, KYC
   documents, e-mails and DAC7 archive payloads are stored as envelope-encrypted
   blobs; e-mail lookup uses a keyed HMAC blind index.
4. **Database constraints back up business rules.** Partial unique indexes and
   row locks prevent double sales, duplicate active reservations, duplicate
   favorites/reviews/conversations/notifications under concurrency.
5. **Integration with compliance requirements is first-class.** DSA-style trader
   verification, consumer withdrawal rights, DAC7 archive/export and GDPR
   export/erasure/restriction/consent are implemented features, not add-ons.

## 2. Repository layout

```
.
├── backend/                 Spring Boot 3 REST API (Java 17, Maven)
│   ├── src/main/java/cz/bazar/
│   │   ├── controller/      HTTP endpoints and DTO mapping
│   │   ├── service/         business logic and transactional operations
│   │   ├── repository/      Spring Data JPA repositories + aggregate queries
│   │   ├── domain/          JPA entities (no ORM relationship mappings)
│   │   ├── dto/             request/response records with Bean Validation
│   │   ├── security/        JWT, revocation store, rate limiters
│   │   ├── crypto/          AES-GCM + blind index + envelope DEK/KEK
│   │   ├── config/          Spring Security, CORS, WebSocket, properties
│   │   ├── realtime/        WebSocket hub
│   │   ├── scheduler/       cron/fixed-delay background jobs
│   │   └── exception/       ApiException and global JSON error handler
│   ├── src/main/resources/
│   │   ├── application.yml
│   │   └── db/changelog/    24 Liquibase migrations (V1–V24)
│   └── src/test/            unit (*Test) and Testcontainers integration (*IT)
├── frontend/                React 19 + TypeScript + Vite SPA
│   ├── src/pages/           route screens
│   ├── src/components/      reusable UI, maps, pickers, dialogs, caches
│   ├── src/api.ts           single HTTP client (auth, refresh, errors)
│   ├── src/auth.tsx         session context
│   ├── src/realtime.tsx     WebSocket provider
│   ├── src/alerts.tsx       notification/chat badge state
│   ├── nginx.conf           static hosting, /api and /api/ws proxy, headers
│   └── Dockerfile           multi-stage Node build → nginx unprivileged
├── android/                 Kotlin Android app (minSdk 26, target/compile 35)
│   └── app/src/main/java/cz/bazar/android/
│       ├── api/             Retrofit interface + authenticated OkHttp client
│       ├── ui/              activities, fragments, adapters, dialogs
│       └── util/            validation, formatting, images, storage, realtime
├── db-init/                 runtime DB role `bazar_app` bootstrap SQL
├── vault-config/            Vault config and self-bootstrapping entrypoint
├── docker-compose.yml       local/production single-host stack
├── cloudflared.yml          optional Cloudflare tunnel ingress
├── app_image/               application screenshots
├── img/                     logos and screenshots
└── .env.example             environment template
```

## 3. Runtime topology and deployment

`docker-compose.yml` defines the full single-host stack on the private bridge
network `bazar-net`:

| Service | Image / build | Published port | Purpose |
|---|---|---|---|
| `db` | `paradedb/paradedb` (pinned digest) | none | PostgreSQL 18 + `pg_search` BM25 + `cube`/`earthdistance` |
| `db-role-init` | same ParadeDB image | none | one-shot idempotent creation/update of runtime role `bazar_app` |
| `vault` | `hashicorp/vault:1.18.5` (pinned digest) | none | Transit KEK for envelope encryption |
| `redis` | `redis:7.4-alpine` | none | short-lived access-token revocation keys |
| `backend` | build `backend/Dockerfile` | `127.0.0.1:${BACKEND_PORT:-8081}` | Spring Boot API on container port 8080 |
| `frontend` | build `frontend/Dockerfile` | `127.0.0.1:${FRONTEND_PORT:-3000}` | nginx serving SPA + `/api` proxy |
| `cloudflared` | `cloudflare/cloudflared` | none | optional profile `tunnel` |

Operational hardening in compose:

- All containers use `read_only: true` with tmpfs where needed, `no-new-privileges`,
  `cap_drop: ALL` (Vault adds only `SETUID`, `SETGID`, `CHOWN` to drop to the
  `vault` user on first start), memory/CPU limits, JSON log rotation, and health
  checks.
- Only backend and frontend ports bind to loopback. Database, Redis and Vault
  are reachable only inside `bazar-net`.
- Persistent named volumes: `pgdata`, `redis-data`, `vault-data`,
  `vault-secrets` (init output/unseal key, Vault-only), `vault-approle`
  (AppRole credentials, shared read-only with backend).
- Backend starts only after `db`, `vault` and `redis` are healthy.
- Database owner role (`POSTGRES_USER`) is used by Liquibase for DDL. The
  application datasource connects as `bazar_app`, which has DML rights on
  `public` and `archive` schemas but no DDL/ownership rights.

### Vault bootstrap and key flow

`vault-config/entrypoint.sh` is idempotent and handles a clean host without
manual steps:

1. Start Vault with file storage (`vault-data`) and TCP listener on
   `vault:8200` (HTTP only inside the private network).
2. If not initialized, run `vault operator init` with one unseal key; persist
   `unseal.key`, `root-token` and `init.txt` in `vault-secrets`.
3. Unseal using the persisted key (or legacy `VAULT_UNSEAL_KEY`).
4. Enable Transit, create AES-256-GCM key `VAULT_KEY_NAME` (default
   `seller-profile-kek`), configure annual auto-rotation (`8760h`), create the
   least-privilege `app-transit` policy (`encrypt`/`decrypt` only) and AppRole
   `poslitodal-app`, then write `VAULT_ROLE_ID`/`VAULT_SECRET_ID` to
   `/vault/approle/approle.env`.
5. Revoke the temporary root token created at init.

`backend/entrypoint.sh` waits for `approle.env`, loads only those two variables
if they are not already in the environment, and starts `java -jar app.jar`.
The backend never sees the unseal key or root token.

### Frontend container and proxy

Multi-stage Docker build: Node 22 runs `npm ci` and `npm run build` with
`VITE_API_URL` injected as a build arg (default `/api`), then nginx-unprivileged
serves `dist/`.

`frontend/nginx.conf`:

- SPA fallback to `index.html`.
- `/api/ws` → `http://backend:8080/ws` with WebSocket upgrade headers and long
  read timeout.
- `/api/` → `http://backend:8080/` with `client_max_body_size 6m` (backend
  limit is 5 MB).
- Security headers: CSP, `X-Content-Type-Options`, `Referrer-Policy: no-referrer`,
  `X-Frame-Options: DENY`; `index.html` no-cache, hashed assets long-cache.
- Access log masks the last IPv4 octet (IPv6 shown as `masked`).

### Cloudflare tunnel (optional)

Profile `tunnel` starts `cloudflared` with `cloudflared.yml` routing
`poslitodal.ondrej-skutil.eu` to `frontend:8080` and
`poslitodal-api.ondrej-skutil.eu` to `backend:8080`. Credentials are mounted
from `CLOUDFLARED_CRED_FILE`.

## 4. Backend architecture

### 4.1 Stack and package structure

- Java 17, Spring Boot 3.2.5 (`spring-boot-starter-web`, `validation`,
  `data-jpa`, `security`, `data-redis`, `websocket`, `actuator`).
- Liquibase owns schema; Hibernate runs `ddl-auto: validate` only.
- Lombok for boilerplate; JJWT 0.12.6 for tokens; ImageIO + TwelveMonkeys WebP
  + metadata-extractor for photo processing; Testcontainers 1.20.4 for
  integration tests.
- Package `cz.bazar` is layered by technical role. `controller` handles HTTP and
  Bean Validation, `service` owns business logic and transactions,
  `repository` holds Spring Data interfaces and native aggregate queries,
  `domain` holds entities, `dto` holds Java records.

Entities have **no JPA relationships**: foreign keys are plain `Long` fields and
database constraints enforce referential integrity. Services assemble responses
explicitly; this keeps queries predictable and avoids lazy-loading traps.

### 4.2 Request pipeline and API conventions

Typical request path:

```
HTTP request
  → CORS filter (configured explicit origins)
  → JwtFilter (optional Bearer token; local signature/exp check + Redis revocation check)
  → Spring Security authorization (public routes, @PreAuthorize-equivalent URL matchers)
  → controller (@Valid DTO)
  → service (@Transactional business rules, ownership/role checks, row locks)
  → repositories / native SQL
  → DTO response
```

Conventions:

- **Base API** is `/` (no `/api` prefix in backend; nginx strips `/api`).
- **Authentication**: `Authorization: Bearer <accessToken>`; missing/invalid
  token gives `401`, wrong role `403`.
- **Errors**: JSON `{ "code": "...", "messageCs": "..." }`.
  `ApiException` maps domain errors; `GlobalExceptionHandler` maps validation,
  upload size, integrity conflicts, Redis unavailability and unexpected errors.
- **Pagination**: `{ "data": [...], "nextCursor": "..." }`, default page sizes
  typically up to 50. Listing search cursor encodes sort key + id so keyset
  pagination works for `newest`, `priceAsc`, `priceDesc`, and `relevance`.
- **IDs** are numeric database IDs. **Money** is `NUMERIC(11,2)` CZK (range
  0.01–100,000,000.00 in `PriceRules`). **Timestamps** are `OffsetDateTime`.
- **DTO naming** follows unified `*Request` / `*Response` records across
  controllers.
- `GET /health` checks DB connectivity and Redis `PING`, returning
  `{"status":"UP|DOWN","db":"UP|DOWN","redis":"UP|DOWN"}` with HTTP 503 when
  either dependency is down.

### 4.3 Security model

#### Authentication and sessions

- Password hashing: BCrypt cost 12 (`SecurityConfig.passwordEncoder`).
- `JwtService` refuses to start without `JWT_SECRET`, rejects known repository
  defaults, and requires at least 32 bytes.
- **Access token** (15 min default): claims `sub` (user id), `typ=access`,
  `sid` (refresh-token family id), `ver` (user `auth_version`), `roles`, `exp`.
  No e-mail or password in the token.
- **Refresh token** (30 days default): signed JWT with `jti`, `sub`, `typ=refresh`,
  `ver`, `exp`; only a SHA-256 hash plus `family_id` is stored in
  `refresh_tokens`. Every refresh rotates the token and links
  `replaced_by_jti`. Reuse of an already-revoked token is treated as theft and
  revokes the entire family.
- Web receives the refresh token as an `httpOnly`, `SameSite=Lax` cookie
  (`bazar_refresh`, `Path=/`, `Secure` when request is HTTPS or forwarded as
  HTTPS), while Android/tests receive it in the JSON body. Refresh accepts body
  token first, then cookie.
- `POST /auth/logout` revokes the token family and clears the cookie.
  `POST /auth/change-password` verifies the current password, increments
  `users.auth_version`, revokes all refresh families, writes the new version to
  Redis and clears the cookie.
- `JwtFilter` parses the token and checks `TokenRevocationStore` (Redis) for:
  blocked/deleted user marker, revoked session family, or auth-version mismatch.
  If Redis is unreachable the request fails closed with `503 AUTH_UNAVAILABLE`.
  `CurrentUserService.require()` additionally verifies the user still exists,
  is not deleted and is not blocked when loading the entity.
- `TokenRevocationStore` keys have TTL = access-token lifetime + 30 s grace:
  `revoked:user:{id}` (`blocked`/`deleted`), `revoked:sid:{familyId}`,
  `authver:{id}`.

#### Roles and permissions

`user_roles` is a many-to-many table with values `SUPPORT`, `COMPLIANCE`,
`FINANCE`, `ADMIN`. Registration never grants roles. The first admin is added
manually in SQL; subsequent role changes go through
`PUT /admin/users/{id}/roles` (ADMIN only, with self-demotion and last-admin
protection).

URL authorization in `SecurityConfig`:

| Path group | Required role(s) |
|---|---|
| `/admin/verifications/**`, `/admin/audit/**`, `/admin/users/*/restriction` | `COMPLIANCE` |
| `/admin/dac7/**` | `FINANCE` |
| `/admin/encryption/**`, `/admin/users/*/roles` | `ADMIN` |
| `/admin/users/**` | `SUPPORT` or `ADMIN` |
| `/admin/moderation/**`, `/admin/disputes/**` | `SUPPORT` |
| other `/admin/**` | `ADMIN` |
| public reads: health, auth, listings/search/feed/detail/images/rights, public profiles/badges/rating/reviews, geo, chat interest | `permitAll` |
| `/ws`, `/ws/**` | `permitAll` (authenticated by first WebSocket message) |
| everything else | authenticated |

Role changes increment `auth_version` and revoke sessions, so old tokens stop
working immediately; the user re-authenticates to receive a new token carrying
new roles. Role checks in services are also explicit for ownership/participant
rules.

#### Rate limiting, CORS and headers

- In-memory sliding-window rate limiter (`SlidingWindowRateLimiter`) with
  bounded key map; configurable via `app.rate-limit.*` (defaults per 60 s:
  login 10/IP, register 5/IP, chat 30/user, offer 10/user, report 10/user,
  reservation 20/user, geo 60/IP, password 5/user, refresh 30/IP). Returns
  `429 RATE_LIMITED`. This is per-instance/in-memory, not a distributed limiter.
- Optional `TRUSTED_PROXY=true` enables `ForwardedHeaderFilter` so IP-based
  limits use `X-Forwarded-For`; must only be enabled behind a trusted proxy.
- CORS allows explicit origins from `CORS_ORIGINS`, methods
  GET/POST/PUT/PATCH/DELETE/OPTIONS, headers Authorization/Content-Type/Accept,
  credentials enabled (needed for the refresh cookie).
- Spring Security adds CSP and `Referrer-Policy: no-referrer`; nginx adds the
  browser-facing header set.
- Multipart limit 5 MB (`spring.servlet.multipart`).
- No raw SQL string concatenation; native queries use bound parameters.

### 4.4 Data model and migrations

Liquibase master registers `V1`–`V24` SQL changesets. Important extensions:
`citext`, `cube`, `earthdistance`, and tolerant `pg_search` (falls back to
ILIKE if ParadeDB extension is unavailable).

Core tables:

| Area | Tables |
|---|---|
| Identity | `users`, `user_roles`, `seller_tax_profile`, `kyc_documents`, `refresh_tokens`, `data_encryption_keys` |
| Marketplace | `listings`, `listing_images`, `favorites`, `notifications`, `reports` |
| Transactions | `reservations`, `transactions`, `reviews`, `review_disputes` |
| Communication | `conversations`, `messages` |
| Governance | `consents`, `audit_log` |
| DAC7 archive (separate schema) | `archive.dac7_sellers`, `archive.dac7_sales` |

Notable schema details:

- `users`: encrypted `email_enc` + HMAC `email_bidx` (unique partial index) +
  `email_bidx_key_version`; legacy plaintext `email` remains nullable but is
  cleared by startup migration. Also `auth_version`, `blocked_at`,
  `block_reason`, `processing_restricted_at`, `deleted_at`.
- `seller_tax_profile`: encrypted `full_name`, `date_of_birth`, `street`,
  `city`, `postal_code`, `country`, `tax_id`, `ico`, `iban`; verification state
  (`verification_status`, note, verified_at/by, legacy `verified`) and legacy
  `id_doc_bytea` (migrated to `kyc_documents` and nulled).
- `kyc_documents`: envelope-encrypted `content_enc` plus `sha256`, `mime`,
  `size_bytes`, `key_id`, `status` (`live`/`archived`/`deleted`), retention and
  lifecycle timestamps. KYC content never lives in `seller_tax_profile`.
- `listings`: statuses `active`, `deleted`, `removed`, `completed`; immutable
  `seller_type_snapshot` copied from the seller at creation and into
  transactions/reservations; `price_czk NUMERIC(11,2)`; optional coordinates.
- `listing_images`: full data + `thumb_data`/`medium_data`, dimensions,
  `sort_order`; max 10 per listing enforced in service; index on `listing_id`.
- `reservations`: separate lifecycle from sales. Statuses `pending`,
  `confirmed`, `cancelled`, `expired`, `completed`. Partial unique indexes
  enforce one active (`pending`/`confirmed`) reservation per listing+buyer and
  one `confirmed` reservation per listing. `seller_type_snapshot` and price are
  copied at reservation time.
- `transactions`: statuses `completed`/`withdrawn` (CHECK constraint), price,
  seller-type snapshot, `completed_at`, `withdrawn_at`, `withdrawal_reason`,
  `confirmed_at`. Created only by completing a confirmed reservation.
- `reviews`: two-way reviews (`reviewee_role` = `seller`/`buyer`), unique
  `(transaction_id, reviewer_id)`, rating 1–5, `moderation_status`
  `visible`/`removed`, optional response text.
- `review_disputes`: one open dispute per review (partial unique index), status
  `open`/`upheld`/`rejected`, resolution metadata.
- `conversations`: unique `(buyer_id, seller_id, listing_id)` and `hidden_at`
  for moderator takedown. `messages`: `kind` `user`/`offer`/`system`, body,
  optional `offer_price_czk`, `offer_status` (`pending`/`accepted`/`rejected`),
  `offer_accepted_at`.
- `favorites`: unique `(user_id, listing_id)`, `price_at_save` for price-drop
  badges. `notifications`: `price_drop` type with partial unique index
  `(user_id, listing_id, new_price_czk) WHERE read_at IS NULL`.
- `reports`: target type `listing`/`review`/`chat`, reason, `trusted_flagger`,
  status `open`/`approved`/`removed`.
- `consents`: append-only history of purposes/grant/created_at.
- `audit_log`: actor, action, target, actor role, purpose, fields, request id;
  database trigger `audit_log_no_update` makes it append-only (UPDATE/DELETE
  raise an exception).
- `data_encryption_keys`: `domain` (`seller_profile` or `dac7_archive`),
  `cohort` (year for archive), wrapped DEK, status
  `active`/`retired`/`destroyed`, `rotated_from`, `destroyed_at`. Partial unique
  index enforces one active key per domain+cohort.
- `archive.dac7_sellers` / `archive.dac7_sales`: isolated schema with no FKs to
  live users; JSON payloads encrypted with the cohort DEK; `retention_until`.

Migration history (themes): V1 base schema + extensions; V2 DAC7/admin/consents/
audit; V3–V4 favorites; V5 old reservation idempotency; V6 notifications; V7
review disputes; V8 trader verification; V9 withdrawal; V10 admin governance;
V11 envelope keys; V12 refresh tokens; V13 nullable tax profile; V14 hidden
conversations; V15 decimal prices; V16 DAC7 listing index; V17 image variants;
V18 auth version; V19 chat offers/system messages; V20 two-way reviews; V21
reservation confirmation; V22 reservation/transaction split; V23 GDPR/DAC7
hardening (RBAC, encrypted e-mail, KYC table, archive schema, audit metadata,
processing restriction); V24 moves KYC content back into encrypted DB column.

### 4.5 Cryptography and data protection

#### Envelope encryption (DEK/KEK)

- **DEK** is a random 32-byte AES-256 key generated in application memory. Only
  its wrapped form is stored in `data_encryption_keys.wrapped_dek`.
- **KEK** lives in Vault Transit (`VAULT_KEY_NAME`) and never leaves Vault. The
  backend uses AppRole credentials and calls only Transit encrypt/decrypt.
- Blob format: `[key_id: 8 bytes big-endian][IV: 12 bytes][ciphertext + GCM tag]`.
  Decryption resolves `key_id` to a DEK (cached in memory for 300 s by default),
  unwraps via KEK if needed, and fails loudly on unknown/destroyed key or
  authentication failure — there is no silent plaintext fallback.
- Domains:
  - `seller_profile` (live tax profile and live KYC): one active DEK, rotated
    annually by scheduler or `POST /admin/encryption/rotate-dek`; old DEKs become
    `retired` and still decrypt old blobs.
  - `dac7_archive` cohort per tax year: lazily created on first archive write;
    after retention expiry, archive rows are removed and unreferenced keys are
    marked `destroyed` (wrapped DEK deleted) for cryptographic erasure.
- `KekConfig` supports an explicit dev/test `KEK_LOCAL_FILE` fallback only when
  `VAULT_ENABLED=false` and refuses it under the `prod` profile; otherwise missing
  Vault configuration fails startup.

#### E-mail encryption and blind index

`EmailCryptoService` encrypts e-mail with live envelope encryption and computes
an HMAC-SHA256 blind index from normalized lowercase/trimmed e-mail using
versioned 32-byte keys from `EMAIL_BLIND_INDEX_KEYS`
(`1:base64[,2:base64...]`). Lookup (`login`, registration duplicate check, admin
exact e-mail search) queries candidates across configured key versions; writes
use the highest active version.

#### Startup data migration

`DataMigrationRunner` runs after application startup and is idempotent:

1. encrypt legacy plaintext `users.email` values into `email_enc` + blind index
   and clear plaintext;
2. reindex blind indexes when the active HMAC key version changes;
3. migrate legacy `seller_tax_profile.id_doc_bytea` into encrypted
   `kyc_documents` and clear the legacy column;
4. backfill DAC7 archive rows/snapshots for existing completed transactions.

It fails fast on unreadable legacy KYC data rather than silently discarding it.

### 4.6 Domain services and business flows

#### Auth and account

`AuthService` + `RefreshTokenService` + `RefreshTokenTxOps`:

- register validates DTO, checks blind-index uniqueness (`EMAIL_EXISTS`),
  BCrypt-hashes password, creates user with no roles, issues token pair in a new
  refresh family;
- login applies IP rate limit, looks up by blind index, always performs a BCrypt
  compare (dummy hash for unknown e-mails to reduce enumeration/timing), then
  checks deleted/blocked state only after password verification;
- refresh rotates in a transaction with a user row lock (`findByIdForUpdate`),
  validates subject/version/expiry, detects reuse and revokes the family;
- admin role/block/password events revoke refresh families and write Redis
  revocation markers before commit; unblock removes the Redis user marker after
  commit.

#### Listings, images, search and geo

`ListingService`:

- create/update validate price via `PriceRules`, require an active seller,
  enforce the DAC7 publication gate (`SellerService`), snapshot seller type,
  accept coordinates only as a valid pair, and store optional location only
  when explicitly submitted;
- price decrease triggers `NotificationService.notifyPriceDrop` in the same
  transaction;
- delete is soft (`status=deleted`), deletes listing images immediately, cancels
  pending reservations, and is blocked while a confirmed reservation exists;
- details hide `deleted`/`removed` listings; completed listings are visible only
  to transaction participants;
- uploads: max 5 MB, max 10 images/listing, allowed JPEG/PNG/WebP verified by
  magic bytes (header alone is not trusted), max 8000 px side / 40 MP,
  EXIF orientation applied, metadata stripped, full image normalized to JPEG
  max 2048 px except clean in-limit JPEG stored byte-for-byte; thumb (320 px)
  and medium (1280 px) variants generated, with lazy backfill/serving fallback;
  listing row is locked during upload to serialize sort order and count;
- suggestion endpoint guesses category from keyword table and returns price
  context for the sell form.

`SearchService` uses native SQL:

- BM25 via `paradedb.parse` + `paradedb.score` combined with ILIKE substring
  matching for Czech/partial terms;
- filters: category, price range, geo radius using `earth_distance`/`cube`
  (`ll_to_earth`), status `active`;
- keyset cursors: `newest` id, price sorts `price:id`, relevance `score:id`;
  relevance pagination scans ordered chunks in Java because ParadeDB does not
  allow filtering `score()` in WHERE/subquery;
- if ParadeDB/extension queries fail it logs a warning and falls back to
  parameterized ILIKE + haversine SQL with the same ordering/cursor rules.

`GeoService` proxies Nominatim (`/geo/zip` forward, `/geo/reverse` reverse),
validates ZIP/spec, caches results in a bounded LRU (1000 entries), sets an
8 s timeout and a descriptive User-Agent.

#### Favorites and price-drop notifications

- Favorites are server-backed for logged-in users and localStorage-backed for
  guests on web; guest favorites merge into the account after login.
- `FavoriteService` stores `price_at_save`; listing/favorites responses expose
  price-drop metadata.
- `NotificationService.notifyPriceDrop` fans out to users who favorited the
  listing, excluding the seller, deduplicates via unread partial unique index,
  inserts notifications in independent transactions (`IntegrityTxOps`) so a
  race duplicate does not roll back the price change, and publishes realtime
  `notification` events after commit.

#### Chat, offers, reservations, sales and reviews

- **Chat**: `ChatService.getOrCreate` creates one conversation per buyer/seller/
  listing (including race fallback), only for active listings, blocks
  self-contact and hidden conversations. Messages are plaintext in DB for
  moderation; bodies max 8 KB. Message kinds: `user`, `offer`, `system`.
- **Offers**: a buyer sends a structured offer message. Seller may accept or
  reject. Acceptance locks the listing, updates listing price to the offered
  price (subject to seller profile gate), assigns a confirmed reservation to
  that buyer via `ReservationService.reserveForBuyer` (cancelling other active
  reservations and notifying their conversations with system messages), rejects
  other pending offers in the same conversation, writes a system message, and
  keeps the listing `active` but shown as reserved. Rejection changes only the
  offer status.
- **Reservations**: `ReservationService.reserve` (buyer "buy now") creates a
  `pending` reservation valid 48 h (`app.reservations.pending-ttl`); idempotent
  per buyer+listing; allowed while other pending reservations exist, blocked if
  a confirmed reservation exists. Seller `confirm` cancels other active
  reservations and sets 7-day confirmed TTL (`confirmed-ttl`). `cancel` allowed
  for participants on pending/confirmed. `complete` requires confirmed status
  and active listing, locks listing row, creates `completed` transaction, copies
  price/seller snapshot, archives sale to DAC7 archive in the same transaction,
  marks reservation `completed`, listing `completed`, cancels other active
  reservations and appends a system chat message. `ReservationExpiryScheduler`
  runs every `expiry-scan-ms` (default 10 min) and expires overdue pending/
  confirmed reservations.
- **Transactions**: `TransactionService` lists/overviews buyer and seller
  history. Consumer withdrawal: only buyer, only completed purchase from a
  `trader` snapshot, within 14 days; sets `withdrawn`, updates DAC7 archive
  status (excluded from report), returns listing to `active` if no other
  completed sale exists, appends chat system message and audits.
- **Reviews and disputes**: after completion each participant may review the
  other once (`REVIEW_EXISTS` plus unique index); reviewee may post one response.
  Reviewee can open one dispute per review; `SUPPORT` resolves `uphold` (review
  becomes `removed` and excluded from ratings/badges) or `reject`. `UserService`
  computes badge thresholds: verified trader, trusted seller (≥4.5 from ≥3
  reviews), highly rated (≥4.8 from ≥5), experienced (≥10 completed sales),
  clean record (no moderation-removed review without an upheld dispute).

#### Moderation

`ModerationService`:

- reports target existing listing/review/chat, rate-limited per user; trusted
  flagger is assigned server-side for ADMIN/SUPPORT or users with ≥3 previous
  reports resolved `removed`;
- queue is sorted trusted flaggers first; admin detail returns target content
  (listing, review with response, or full chat transcript including hidden
  conversations) and is audited;
- `approve` closes report as approved (no content change); `remove` applies
  takedown: listing `removed`, review `moderation_status=removed`, chat
  conversation `hidden_at` set (messages retained for audit, conversation hidden
  from participants and closed to new messages). Decisions and reads are
  audited.

#### DAC7

- Threshold for reporting: ≥30 completed sales or ≥50,000 CZK in a calendar
  year. Seller status endpoint computes current-year completed transaction count
  and sum.
- Publication gate (`SellerService.requirePublishableForNewListing` /
  `...ForListingUpdate`) uses current-year listing count/sum (including
  soft-deleted listings, to prevent counter reset) for private sellers; traders
  must always have complete core tax profile, `ico`, live KYC document and
  self-certification. Placeholder text `"—"` counts as missing. Updating price
  re-evaluates the threshold and locks the seller row.
- `Dac7ArchiveService` is the only source for reports: completed sale creates/
  updates encrypted seller snapshot and sale payload under the year's cohort
  key; withdrawal updates archived sale status; profile updates refresh existing
  seller snapshots; account deletion ensures archive before erasing live data;
  startup backfills existing completed sales.
- `Dac7Service` builds year summary and CSV/XML exports for sellers and sale
  detail lines, with CSV formula-injection neutralization and XML escaping.
  Exports and summaries are audit-logged. `Dac7Scheduler` runs yearly on Jan 5
  03:00 to log yearly collection/moderation summary.

#### GDPR and retention

- `GdprService.exportMe` returns all non-DAC7 personal data in batches:
  encrypted e-mail decrypted for the owner, profile basics, consents history,
  listings, favorites, reservations, transactions, reviews given/received,
  messages sent/received, conversations, disputes, reports, notifications, with
  an explicit note that tax profile, KYC and DAC7 records are excluded under
  legal retention and available through compliance.
- `softDeleteMe` locks the user, archives DAC7 sales if any (and moves live KYC
  to archived cohort key), otherwise purges KYC; deletes live tax profile,
  favorites, notifications, reservations, sent messages, reports, disputes,
  reviews and listing images; anonymizes listings (titles/descriptions/
  coordinates cleared, active -> deleted); scrubs user e-mail/name/password/
  roles, sets `deleted_at`, bumps `auth_version`, revokes all refresh tokens and
  writes Redis revocation markers; audit logs the erasure with DAC7 hold detail.
- `setProcessingRestriction` (COMPLIANCE) toggles `processing_restricted_at`
  (GDPR art. 18) and blocks granting new consents while restricted.
- `RetentionService` (daily `app.retention.cron`, default 02:30):
  - deletes listing images and conversations/messages for completed sales older
    than `RETENTION_SALE_CONTENT_DAYS` (default 90), skipping content with open
    reports;
  - purges expired archived KYC, expired DAC7 archive rows, destroys
    unreferenced archive keys;
  - deletes transactions/reviews/disputes older than `RETENTION_DAC7_YEARS`
    (default 10) counted from Jan 1 of cutoff year;
  - audit logs every run.

#### Realtime

`RealtimeHub` is a Spring WebSocket handler on `/ws`:

- client sends `{"type":"auth","token":"<access token>"}` within 10 seconds;
  server validates JWT type/claims, Redis revocation status and user existence/
  blocked/deleted state, then responds `{"type":"ready","userId":...}`;
  invalid auth gets `auth_error` and close;
- supports `{"type":"ping"}` → `{"type":"pong"}`; unsupported/invalid JSON
  closes or is ignored per protocol;
- events sent to connected users: `chat_message`, `conversation_changed`,
  `notification`; `RealtimeService` publishes only after the originating DB
  transaction commits;
- `RealtimeRevalidationScheduler` periodically rechecks active sessions against
  Redis (default 30 s) and closes revoked/blocked/deleted sessions; container
  idle timeout 2 h and text message buffer 16 KiB are configurable;
- allowed origins come from `CORS_ORIGINS`.

### 4.7 Schedulers

| Scheduler | Trigger | Work |
|---|---|---|
| `ReservationExpiryScheduler` | fixed delay 10 min | expire overdue pending/confirmed reservations |
| `RetentionScheduler` | cron 02:30 daily | sale content cleanup, archive/KYC/transaction retention, key destruction |
| `KeyRotationScheduler` | cron Jan 1 03:00 | rotate live `seller_profile` DEK, audit |
| `RealtimeRevalidationScheduler` | fixed delay 30 s | revalidate WebSocket sessions against revocation store |
| `Dac7Scheduler` | cron Jan 5 03:00 | yearly DAC7 collection log + moderation summary + audit |

### 4.8 REST API surface

All endpoints are JSON unless noted; errors follow `{code, messageCs}`. This is
the controller-level map:

| Group | Prefix | Main endpoints |
|---|---|---|
| Health | `/health` | `GET /health` (public; DB + Redis status) |
| Auth | `/auth` | `POST /register`, `/login`, `/refresh`, `/logout`; authenticated `POST /change-password` |
| Users/seller | `/users`, `/seller` | `GET /users/{id}`, `/badges`, `/rating`, `/reviews`; `GET/PATCH /users/me/seller-info`; `POST /users/me/id-document`; `GET /seller/me/dac7-status`, `/verification`; `GET/PATCH /seller/me/location`; `GET /users/me/export`; `DELETE /users/me`; `GET/POST /consents` |
| Listings | `/listings` | `POST /`; `GET /mine`; `GET/PUT/DELETE /{id}`; `POST /{id}/images`; `DELETE /{id}/images/{imgId}`; `GET /{listingId}/images/{imgId}?variant=...`; `GET /{id}/rights-info`; `GET /search`; `GET /feed`; `GET /suggest` |
| Favorites | `/favorites` | `GET /ids`, `GET /mine`, `POST /{listingId}`, `DELETE /{listingId}` |
| Notifications | `/notifications` | `GET /`, `GET /unread-count`, `POST /{id}/read`, `POST /read-all` |
| Chat | `/chat` | `POST /conversations`, `GET /conversations`, `GET /conversations/summary`, `GET /conversations/{id}`, `POST /messages`, `GET /conversations/{id}/messages`, `POST /conversations/{id}/offers/{messageId}/accept|reject`, `POST /conversations/{id}/reserve`, public `GET /interest?listingId=` |
| Reservations | `/reservations` | `GET /mine`, `POST /`, `POST /{id}/confirm`, `POST /{id}/cancel`, `POST /{id}/complete` |
| Transactions/reviews | `/transactions`, `/reviews` | `GET /transactions/mine`, `/overview`; `POST /transactions/{id}/withdraw`; `GET /transactions/{id}/withdrawal-rights`; `POST /transactions/{id}/review`; `POST /reviews/{id}/response`; `POST /reviews/{id}/dispute`; `GET /reviews/disputes/mine` |
| Moderation/geo | `/moderation`, `/geo` | `POST /moderation/reports`; public `GET /geo/zip`, `GET /geo/reverse` |
| Admin | `/admin` | moderation queue/detail/approve/remove; disputes queue/resolve; verifications list/approve/reject/document; audit list; users list/roles/restriction/block/unblock; DAC7 summary/export (GET/POST, CSV/XML); encryption status/rotate-dek |

Pagination responses use `{data, nextCursor}`. Most read endpoints return DTO
records whose JVM field names are serialized in camelCase matching
`frontend/src/types.ts` and Android `BazarApi`.

## 5. Frontend architecture

### 5.1 Stack and bootstrapping

React 19, React Router 7, TypeScript 5 strict (`noUnusedLocals`,
`noUnusedParameters`, `verbatimModuleSyntax`), Vite 8, Tailwind CSS 3, Leaflet/
react-leaflet for maps, oxlint for linting, Vitest + Testing Library + jsdom
for tests.

`src/main.tsx` mounts `App.tsx`:

```
AuthProvider
  └── BrowserRouter → Shell
        └── RealtimeProvider(user)
              └── AlertsProvider(user)
                    └── ToastHost + Layout + Routes
```

Routes (Czech URLs): `/` (home/search), `/hledat` redirect, `/inzerat/:id`,
`/inzerat/:id/upravit`, `/prihlaseni`, `/registrace`, `/prodat`, `/ucet`,
`/seller-info` redirect, `/obchody`, `/oblibene`, `/profil/:id`, `/chat` and
`/chat/:id`, `/admin` plus section routes `/admin/moderation`, `/disputes`,
`/verifikace`, `/uzivatele`, `/audit`, `/dac7`. Large/rare pages (`Admin`,
`Chat`, `Deals`, `Account`, `Favorites`, `Profile`, `EditListing`) are lazy
loaded.

### 5.2 HTTP client, auth and session state

`src/api.ts` is the single API client:

- `API_URL` = `import.meta.env.VITE_API_URL ?? "/api"`.
- Access token is kept **only in JS memory**; a non-sensitive
  `localStorage["bazar-session"]` marker tells the UI a session likely exists
  across reloads. Refresh token is an httpOnly cookie sent with
  `credentials: "include"`; legacy localStorage tokens are migrated once and
  removed.
- `refreshSession()` uses a single-flight promise so parallel 401s cannot race
  refresh-token rotation. `request()` retries an authenticated request once
  after successful refresh; terminal refresh failure calls `expireSession()`
  (clears tokens/user marker and dispatches an auth-changed event).
- `downloadFile()` uses the same auth/refresh path for protected admin exports.
- API failures normalize to `ApiError(status, messageCs/code)`; UI displays
  `messageCs` directly.
- `src/types.ts` mirrors backend DTOs; `npm run build` fails on contract type
  drift.

`src/auth.tsx` stores `{id, displayName, isAdmin, roles}` in localStorage for UI
rendering and decrypts JWT roles for visibility only (server enforces access).
On reload it bootstraps the session with `refreshSession()` before mounting the
app tree. Logout calls server logout, clears memory/local state and triggers
`AUTH_EVT`.

### 5.3 State, realtime and local-only data

- `src/realtime.tsx` opens WebSocket to `ws(s)://.../ws` derived from
  `API_URL` (relative `/api` becomes `/api/ws`), authenticates with first
  `auth` message, reconnects with exponential backoff (max 15 s), pings every
  25 s, and exposes `subscribe()` event bus. Server events update open chat and
  alert state immediately.
- `src/alerts.tsx` holds unread price-drop notifications and chat alerts. When
  WebSocket is connected it relies on realtime events; otherwise it polls
  `/notifications` + `/conversations/summary` every 20 s. Read-message state is
  local (`bazar-seen` in localStorage) because backend has no read receipts.
- `src/cache.ts` is a small TTL in-memory cache used for seller/rating data.
- `src/components/favs.ts` backs favorites server-side when logged in and in
  localStorage for guests; guest favorites merge after login.
- Listing draft in `Sell.tsx` is autosaved per user in localStorage (photos are
  not persisted); recently viewed listings are also local.
- `ConsentBanner` + `ConsentSettings` implement cookie/location/marketing/
  analytics consent UI; local cookie choice is synchronized to the backend
  consent history; server history is append-only and current state is latest
  entry per purpose.

### 5.4 Pages and components

- **Home/Search** (`Home.tsx`, `Search.tsx`) — integrated catalog and search
  with query/category/price/sort/radius filters, ZIP-to-coordinates lookup,
  recent items, map/list presentation, and cursor "load more".
- **Listing detail** (`ListingDetail.tsx`) — gallery/lightbox, map, seller
  badges/rating, favorites, buy/contact/offer actions, consumer withdrawal
  info, report dialog, review/dispute/response UI for eligible transactions.
- **Sell/Edit** (`Sell.tsx`, `EditListing.tsx`) — validated form, category/price
  suggestions (`SmartFill`), location picker with Leaflet and profile prefill,
  photos with client-side compression/preview, save profile-location prompt,
  duplication (`?copy=`), draft persistence.
- **Auth/Profile/Account** — login/register, public profile reviews, tax
  profile & KYC upload, verification status, own listings, consents, GDPR
  export/delete.
- **Chat** (`Chat.tsx`) — conversation list/summaries, live messages, quick
  replies, structured price offers with accept/reject, reservation actions,
  report chat; hidden conversations show as unavailable.
- **Deals/Favorites/Notifications** — buyer/seller transaction overview and
  withdrawal/review flows, favorites with price-drop badges, notification inbox.
- **Admin** (`Admin.tsx`) — role-gated sections for moderation queue/detail,
  disputes, trader verification (document preview via authenticated fetch),
  users (search/block/roles), audit log, DAC7 summary/export.
- Components cover form validation (matching backend rules), location/ZIP/
  reverse geocoding, image picker/upload, maps, dialogs, focus trap, toasts,
  cookie banner, share links, and formatting (`money.ts`, `Czk` equivalent).
- Styling: Tailwind utility classes with custom theme colors in
  `tailwind.config.js` / `index.css`; build output in `dist/`.

### 5.5 Frontend build and hosting

Vite dev server proxies `/api` (including WebSocket) to `VITE_API_URL` (default
`http://localhost:8081` in `vite.config.ts`); production build embeds
`VITE_API_URL` at build time (default `/api`), and nginx proxies same-origin
requests to backend. Type checking is part of `npm run build`.

## 6. Android architecture

### 6.1 Stack and structure

Kotlin 2.0.21, Android Gradle Plugin 8.5.2, Gradle 8.10.2, Java 17, minSdk 26,
compile/targetSdk 35. ViewBinding and XML layouts (no Compose), Material
Components, Retrofit 2.11 + OkHttp 4.12 + Gson converter, AndroidX Security
Crypto + EncryptedSharedPreferences, ExifInterface, osmdroid (OpenStreetMap
tiles). Unit tests use JUnit 4 + MockWebServer; UI tests use Espresso.

Manifest activities: `MainActivity` (launcher, singleTop), `AuthActivity`,
`DetailActivity`, `EditActivity`, `ChatActivity`, `ProfileActivity`,
`AccountActivity`, `DealsActivity`, `NotificationsActivity`, `AdminActivity`.
Network security config is release-strict (`cleartextTrafficPermitted=false`),
with a debug override permitting cleartext for LAN/emulator development.

### 6.2 API client and token handling

- `api/BazarApi.kt` is a Retrofit interface mirroring the backend endpoints;
  responses are `JsonObject` and parsed defensively by `util/J.kt` (missing/null
  fields never crash).
- `api/BazarClient.kt` is a process-wide singleton created after the server URL
  is known. It owns an OkHttp `AuthInterceptor` (Bearer header) and
  `TokenAuthenticator` (single-flight refresh on 401 via a lock: if another
  request already refreshed, reuse new token; otherwise call `/auth/refresh`,
  save rotated refresh token, retry once, clear session on rejection; network
  errors keep tokens).
- Tokens are stored in `EncryptedSharedPreferences` backed by Android Keystore
  (AES256-GCM/SIV), with a fallback to plain shared preferences (a deliberate
  best-effort path). `allowBackup=false`.
- Default server URL is `http://10.0.2.2:8081` (emulator host). Users can
  change it in *More → Server URL*; `ServerUrl` validation requires HTTPS in
  release builds and allows HTTP only for loopback/emulator, and in debug builds
  for LAN development.
- Admin UI visibility is derived from the non-empty `roles` array claim in the
  access token (`jwtStringListClaim`), updated automatically after token
  refresh. The client only uses this for UI visibility; all access remains
  enforced server-side.

### 6.3 UI and local state

- `MainActivity` bottom navigation: Home (feed + search + recent), Sell,
  Favorites, More. It polls alert counts, listens to realtime broadcasts,
  manages login-required tab redirect, and handles copy-listing intents.
- `HomeFragment` implements search filters (query/category/price/sort/ZIP
  radius), profile-location prefill, pagination, recently viewed and cards.
- `SellFragment` / `EditActivity` implement listing form with validation,
  image compression/upload, draft storage per user (`ListingDraftStore`),
  location picker via osmdroid/`Maps`, and save-location prompt.
- `DetailActivity` shows gallery/photo strip, map, seller info/rating/badges,
  favorite toggle, buy/contact/offer/report/review actions, share intents.
- `ChatActivity` mirrors conversations, messages, structured offers, reservation
  actions, quick replies, realtime updates plus polling fallback.
- `DealsActivity`, `NotificationsActivity`, `ProfileActivity`,
  `AccountActivity` (tax profile, KYC doc upload, verification/DAC7 status,
  own listings, consents, GDPR export/deletion), `AdminActivity` (role-gated
  moderation, disputes, verifications, users, audit, DAC7 summary/export).
- `util/` contains shared formatters/validators (`Czk`, `Dates`, `ChatTime`,
  `Validate`, `Files`), catalogs matching web option codes (`Catalog`), image
  variants/compression (`ImageLoader`, `Compressor`, `ImageVariant`), local
  stores (guest favorites, recent, drafts, seller-info cache), `Realtime`
  WebSocket client (auth first message, reconnect, broadcast intents),
  `Maps`/osmdroid wrapper, `SystemBars`, `Ui` callback, and testable JSON
  helpers. All Czech UI strings live in `res/values/strings.xml` (including
  plurals); layouts contain no hardcoded Czech text.
- Locally stored guest favorites merge after authentication; listing drafts and
  recents are per user; images are compressed client-side and uploaded as
  multipart, with server-side validation still authoritative.

## 7. Testing strategy

| Layer | Framework | Location / commands |
|---|---|---|
| Backend unit | JUnit 5 + Mockito + AssertJ | `backend/src/test/java/**/*Test.java`; `./backend/mvnw.sh test` |
| Backend integration | JUnit 5 + Testcontainers (ParadeDB/PostgreSQL) + HTTP | `backend/src/test/java/cz/bazar/it/*IT.java`; `./backend/mvnw.sh verify` (requires Docker; shared container, unique test data) |
| Frontend unit/component | Vitest + Testing Library + jsdom | `frontend/src/**/*.test.ts(x)`; `cd frontend && npm test` |
| Android unit | JUnit 4 + MockWebServer | `android/app/src/test/**`; `./gradlew :app:testDebugUnitTest` |
| Android UI | Espresso (emulator/device) | `android/app/src/androidTest/**`; `./gradlew :app:connectedDebugAndroidTest` |

Coverage focus is business rules: auth/token rotation and revocation, crypto
roundtrips and key lifecycle, ownership/roles, reservation/transaction state
machines and race conditions, price rules, notifications deduplication, review
disputes/moderation, DAC7 thresholds/CSV/XML, GDPR export/erasure, image
validation/EXIF, search pagination/geo, realtime auth/revalidation, frontend
validation and chat/offer actions, Android API contract/auth/validators/image/
local stores.

`./backend/mvnw.sh` runs Maven inside the pinned Docker image (no local Maven
required); `verify` mounts the Docker socket and host network for Testcontainers.
JaCoCo report is generated under `backend/target/site/jacoco/`.

## 8. Configuration reference

Backend reads configuration from `application.yml` with environment overrides.
Compose passes the `.env` values for the stack; local runs can override the same
Spring properties.

| Property / env | Default | Meaning |
|---|---|---|
| `POSTGRES_USER` / `POSTGRES_PASSWORD` / `POSTGRES_DB` | `bazar` / required / `bazar` | DB owner + database |
| `APP_DB_PASSWORD` | required | password for runtime role `bazar_app` |
| `SPRING_DATASOURCE_URL` | `jdbc:postgresql://localhost:5433/bazar` (app default) | JDBC URL; compose sets `db:5432` |
| `REDIS_PASSWORD` | required in compose | Redis auth; app property `SPRING_DATA_REDIS_PASSWORD` |
| `JWT_SECRET` | required (≥32 B, no known default) | JWT signing key |
| `JWT_ACCESS_MINUTES` / `JWT_REFRESH_DAYS` | `15` / `30` | token lifetimes |
| `JWT_REVOCATION_GRACE_SECONDS` | `30` | Redis TTL grace |
| `EMAIL_BLIND_INDEX_KEYS` | required | `version:base64_32B[,...]` HMAC keys |
| `CORS_ORIGINS` | `http://localhost:3000,http://127.0.0.1:3000` | allowed origins |
| `VAULT_ENABLED` | `true` | use Vault Transit KEK |
| `VAULT_ADDR` / `VAULT_KEY_NAME` | `http://vault:8200` / `seller-profile-kek` | Vault address/key |
| `VAULT_ROLE_ID` / `VAULT_SECRET_ID` | from `/vault/approle/approle.env` | AppRole credentials (env optional legacy) |
| `KEK_LOCAL_FILE` | empty | explicit dev/test local 32-byte KEK when Vault disabled; forbidden in `prod` profile |
| `DEK_CACHE_TTL_SECONDS` | `300` | DEK in-memory cache TTL |
| `ENCRYPTION_LIVE_ROTATION_CRON` | `0 0 3 1 1 *` | annual live DEK rotation |
| `RETENTION_DAC7_YEARS` | `10` | DAC7 retention years |
| `RETENTION_SALE_CONTENT_DAYS` | `90` | sale images/chat cleanup |
| `RETENTION_CRON` | `0 30 2 * * *` | retention job schedule |
| `WS_REVALIDATE_INTERVAL_MS` | `30000` | WebSocket revocation sweep |
| `WS_MAX_SESSION_IDLE_MS` | `7200000` | WebSocket idle timeout |
| `WS_MAX_TEXT_MESSAGE_BUFFER` | `16384` | max WebSocket text frame |
| `RESERVATION_PENDING_TTL` / `RESERVATION_CONFIRMED_TTL` | `48h` / `7d` | reservation lifetimes |
| `RESERVATION_EXPIRY_SCAN_MS` | `600000` | expiry scan interval |
| `TRUSTED_PROXY` | `false` | honor `X-Forwarded-*` behind trusted proxy |
| `GEO_NOMINATIM_BASE` | `https://nominatim.openstreetmap.org` | geocoding base URL |
| `RATE_LIMIT_ENABLED` + `RATE_LIMIT_*` | enabled; values in §4.3 | rate limit tuning |
| `VITE_API_URL` | `/api` | web build/dev API base |
| `BACKEND_PORT` / `FRONTEND_PORT` | `8081` / `3000` | host loopback ports |
| `CLOUDFLARED_CRED_FILE` | `.cloudflared-creds.json` | tunnel credentials path |

## 9. Operational notes and invariants

- **Backups**: DB dump + Vault data (`vault-data`) must be backed up together;
  losing the Vault unseal key or Transit state makes encrypted tax/KYC/DAC7 data
  unrecoverable. `docker compose down -v` destroys all volumes.
- **Key rotation**: annual live DEK rotation keeps old retired keys readable;
  Vault Transit auto-rotates the KEK yearly. DAC7 cohort keys are destroyed after
  retention rather than rotated.
- **Upgrades**: Liquibase runs automatically at backend start; `DataMigrationRunner`
  handles legacy plaintext e-mail, blind-index reindexing, legacy KYC bytes and
  DAC7 backfill. Never edit applied migration files.
- **Security assumptions**: single-host, private Docker network, Vault over HTTP
  only inside that network, loopback-published app ports, TLS terminated by
  Cloudflare tunnel or reverse proxy in production, disk/volume encryption for
  `pgdata` assumed at infrastructure level, backup files stay outside the repo.
- **Known scope boundaries**: chat messages are plaintext at rest for moderation;
  read receipts are client-side; rate limiting is per-process in memory; admin
  checks rely on signed roles plus version revocation; no ORM relationships and
  no payment/escrow integration (payments occur offline between users).
