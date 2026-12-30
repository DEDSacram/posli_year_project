# TODO — PosliToDal

Findings from the audit of HEAD (`c4c2623`, 2026-12-11): backend, frontend,
Android, Docker/infra and docs-vs-code drift. Line numbers refer to that commit
and will drift — search for the quoted code if a line moved.

**How to use:** work top-down. P0 = fix before any real deployment,
P1 = high (correctness/security), P2 = medium, P3 = low / neatpicks.
Documentation drift that the 2026-12-11 unification already fixed in
`README.md` is listed at the end so it isn't re-filed.

---

## P0 — Critical (security / data loss)

- [x] **Default secrets are deployed silently.** `application.yml:41` defaults
  `JWT_SECRET` to a published string (`dev-only-secret-key-…`), DB defaults to
  `bazar/bazar` (`application.yml:7`, `docker-compose.yml:7,67`). Anyone can
  mint admin tokens if env vars are forgotten. → Fail fast on missing/short/
  known-default secrets; use `${VAR:?…}` in prod.
- [x] **Admin by predictable e-mail.** Removed completely: registration never
  grants admin rights, and login/refresh/`loadUserByUsername` trust only
  `users.is_admin`. Admin role is assigned solely by manually changing
  `users.is_admin` in the database; no e-mail or bootstrap secret exists.
- [x] Residual: the *first*-admin registration window was removed together with
  the e-mail bootstrap mechanism (including `ADMIN_EMAIL` and
  `ADMIN_BOOTSTRAP_SECRET`). Existing admin accounts are preserved.
- [x] **Double-sell race.** `TransactionService.java:38-72`: reserving doesn't
  change listing status, `complete()` doesn't check the listing is still
  active, no `@Version`/lock anywhere. Two buyers can both reserve **and**
  complete one item (2× DAC7 sale, 2 reviews). Same-buyer idempotency is also
  racy (losers get generic 409 from the V5 index). → Atomic conditional
  transition (`… where status='active'`) or row lock; translate unique-index
  violations in `reserve()` into "return existing reservation".
- [x] **Refresh tokens irrevocable/reusable.** Fixed server-side: hashed
  server-side records (V12), rotation on every refresh, reuse of a spent token
  revokes the whole family, `POST /auth/logout` revokes. Residual risk kept:
  - [x] **Transport still JS-readable.** Web: refresh token now only in an
    `httpOnly`/`SameSite=Lax` cookie (access token in memory, bootstrap refresh
    on load); Android: Keystore-backed encrypted storage (separate item below).
- [x] **Android: cleartext HTTP + user-typed server URL.** `AndroidManifest.xml:12`
  `usesCleartextTraffic=true`, default `http://10.0.2.2:8081`
  (`BazarClient.kt:79`), arbitrary URL persisted from UI (`MoreFragment.kt:53`).
  Bearer tokens/passwords can go to an attacker server in plaintext.
  → HTTPS-only release builds (`networkSecurityConfig` cleartext for
  debug/emulator only); drop or validate the in-app server override.
- [x] **Android: tokens in plaintext `SharedPreferences`.**
  `BazarClient.kt:19-20,50-55` (access + refresh + userId). → Encrypted
  storage (Keystore-backed `EncryptedSharedPreferences`). (`allowBackup=false`
  in manifest is already good.)
- [x] **Backend can read the Vault root token and unseal key.**
  `docker-compose.yml:43,86` mounts the whole `vault-secrets` volume into the
  backend (which runs as root): it contains `root-token`, `unseal.key`,
  `init.txt` next to `approle.env`. The least-privilege AppRole boundary is
  illusory. → Mount only the single `approle.env` file; revoke the root token
  after bootstrap.
- [x] **DB dump with password hashes sitting in the repo, not gitignored.**
  `backups/bazar-demo-2026-11-26.sql` (+ `.zip`) is untracked but `.gitignore`
  has no `backups/`/`*.sql` patterns — one `git add .` publishes credential
  hashes. → Ignore `backups/`, move dumps encrypted off-repo, rotate demo
  account passwords.
- [x] **Blocked/deleted users keep full access for ≤15 min.**
  `JwtFilter.java:35-43` authenticates from the token alone;
  `CurrentUserService.require()` never checks `blockedAt`/`deletedAt`; demoted
  admins keep the stale `admin` claim. Contradicts docs ("účet je nefunkční").
  → Check blocked/deleted + current admin flag per request, or token-version
  epoch.
- [x] **Hardcoded legacy decryption key in source.** `AesGcmService.java:39-44`
  `LEGACY_DEV_KEY = "dev-only-32-byte-tax-key-…"` with decrypt fallback —
  anyone with the repo can decrypt legacy ciphertexts in a leaked DB
  (contradicts "žádný klíč není v kódu"). Its own comment says delete after
  migration is verified. → Verify `legacyFieldsRemaining: 0` via
  `GET /admin/encryption/status`, then delete the constant + fallback +
  `TAX_ENCRYPTION_KEY` config. Also reject wrong-length keys instead of
  truncating/padding (`Arrays.copyOf` at `:53`, `JwtService.java:22-25`).
  Done: dev-key constant + fallback deleted, wrong-length keys rejected;
  legacy migration service, dual-reading fallback and `TAX_ENCRYPTION_KEY`
  config removed after live DB was verified to have 0 legacy fields remaining.

## P1 — High

### Backend correctness & integrity

- [x] **DAC7 profile bypass via placeholder fields.** `SellerService.java:102-108`
  fills missing tax-profile fields with encrypted `"—"`; `requirePublishable:175`
  and `validateForType:80` only test for `null`, so uploading any ID document
  lets a seller publish with no real name/address/IBAN — and `"—"` lands in the
  official DAC7 export (`Dac7Service.java:81-84`). `validateForType` never
  checks DOB/street/city/postal/country despite its error text. → Drop
  placeholders; validate non-blank decrypted values for all DAC7 fields.
- [x] **DAC7 exports are not audit-logged.** `AdminController.java:132-164`
  writes full IBAN/tax-ID exports with no `audit.log` call (encryption and
  moderation endpoints do audit). Docs claim "každé stažení exportu je
  evidováno". → Audit every summary/export (admin, year, format, detail).
- [x] **Search pagination broken for every sort except `newest`.** Fixed:
  keyset cursors on the real sort tuple (`price:id`, `score:id`, plain `id`);
  fallback geo-filtering moved into SQL (haversine) before LIMIT. Note: the
  primary BM25 query had been silently falling back on every call (ParadeDB
  rejects `score()` in CASE/subquery/WHERE shapes) — now uses the supported
  direct-`score()` flat shape, relevance paging filters `(score,id)` in Java
  over ordered chunks, and primary failures log a WARN.
- [x] **ID-document upload trusts client `Content-Type`; admins decide blind.**
  `SellerService.java:91-94` accepts anything claiming `image/*`/`application/pdf`
  (IT suite enshrines a 12-byte fake PNG, `AbstractIntegrationTest.java:203`),
  and no endpoint ever returns the stored document, so DSA verification
  (`decideVerification:225-255`) approves based on existence/ICO flags only.
  → Magic-byte sniffing + decode validation; admin-only, audited, short-lived
  document retrieval.
- [x] **Listing images: WebP skips all validation/EXIF stripping; decode before
  size checks.** `ListingService.java:154,177-187`: WebP is stored byte-for-byte
  (no decode, no dimension cap, GPS EXIF retained — comment at `:176` admits
  it); re-encode failure falls back to original bytes; JPEG/PNG are fully
  decompressed before the 8000px check (decompression-bomb surface); no
  per-listing image cap; `sortOrder = existing.size()` races (`:162`).
  → Validate by magic bytes (drop WebP or add a decoder), reject on re-encode
  failure, read dimensions from the header first, cap count per listing.
- [x] **GDPR export is not "all personal data"; deletion leaves data live.**
  `GdprService.exportMe:36-51` returns basics + consents + max 100 listings +
  favorite IDs — no tax profile, transactions, reviews, chat, reports. Docs
  promise "Export všech osobních údajů". `softDeleteMe:55-61` only renames +
  drops favorites: e-mail stays unique forever, listings stay `active` and
  reservable, nothing is audit-logged. → Complete paginated export; on delete
  anonymize e-mail, deactivate listings/conversations, audit the erasure
  (keep only what a named retention duty requires).
- [x] **Expired/malformed refresh token returns HTTP 500.** `AuthService.java:67`
  lets JJWT exceptions fall into the generic handler → `500 INTERNAL_ERROR`
  instead of documented `401 INVALID_TOKEN`. → Catch and map to 401.
- [x] **Login leaks account state.** `AuthService.java:49-59` returns distinct
  `ACCOUNT_DELETED`/`ACCOUNT_BLOCKED` **before** password verification, and
  unknown e-mails skip BCrypt — unauthenticated enumeration + timing channel.
  → Generic `INVALID_CREDENTIALS` externally (log real reason), dummy BCrypt
  compare for unknown users.
- [x] **Withdrawn sale makes the listing vanish forever.** Fixed: withdrawal
  restores the listing to `active` when no other completed sale exists;
  `addImage` requires `active`; delete is blocked with a live reservation;
  new chats require an `active` listing. Residual (accepted, product call):
  favorites still list completed items so buyers see what sold.

### Frontend / Android bugs

- [x] **Web refresh race + split-brain session.** `api.ts:40-55,84-87,279-282`:
  no single-flight — parallel 401s (20 s alerts poll, image fetches) race the
  same refresh token; on failure it clears tokens but never clears
  `bazar-user`/auth context, so UI says logged-in while requests go out bare.
  → Single-flight refresh promise; on terminal failure clear session + notify.
- [x] **`downloadFile` skips refresh.** `api.ts:107-112`: DAC7 export uses the
  raw stored token → fails whenever the 15-min access token expired.
  → Route through the same authorized+refresh path as `request()`.
- [x] **Android never refreshes tokens.** `BazarApi.kt:33` defines `refresh()`,
  nothing calls it; no OkHttp `Authenticator` (`BazarClient.kt:65-75`).
  After ~15 min every protected call 401s while `isLoggedIn()` stays true.
  → Authenticator with single-flight refresh + retry once; clear auth on failure.
- [x] **Android ID-document upload always rejected.** `AccountActivity.kt:146,156`
  sends `application/octet-stream` (whole file read into RAM first); backend
  accepts only `image/*`/`application/pdf`. Trader verification upload from
  Android can never succeed. → Derive MIME via `contentResolver.getType(uri)`,
  restrict picker, size-check before reading.
- [x] **Cancel on the withdraw prompt still withdraws.** `Deals.tsx:130-131`:
  `prompt(...) ?? undefined` makes `reason === null` dead — clicking Cancel
  withdraws the contract anyway. → Check `prompt()` for `null` before coercion.
- [x] **nginx serves the SPA with no security headers.** `frontend/nginx.conf:1-15`
  has no CSP/HSTS/`X-Content-Type-Options`/frame protection (CSP exists only on
  backend responses), and long-caches unhashed files (`/logo.png`).
  → CSP allowing Google Fonts + OSM tiles (used in `index.html`, `ListingMap.tsx`),
  `no-cache` for `index.html`, `immutable` only for hashed `/assets/`,
  `server_tokens off`.
- [x] **Prod bundle bakes `http://localhost:8081`.** `frontend/Dockerfile:6`,
  `docker-compose.yml:103`, `api.ts:10`: behind the HTTPS Cloudflare tunnel the
  visitor's browser calls its own localhost (broken/mixed-content). Same cause:
  fresh-clone `npm run dev` fails — no Vite proxy (`vite.config.ts:7`), backend
  CORS defaults to `:3000` while Vite dev is `:5173`.
  → Serve API under a relative `/api` via nginx reverse-proxy to `backend:8080`
  (kills rebuild-per-env too), or require https `VITE_API_URL` at build.

### Infrastructure

- [x] **ParadeDB `:latest` silently jumps PostgreSQL majors.** (Pinned by digest to the build already formatting production pgdata; upgrades now require an explicit dump/restore-tested change.)
  `docker-compose.yml:3` (+ IT image, `AbstractIntegrationTest.java:45`).
  The currently pulled image is PG 18.6 (docs said 16); a pull can jump a major
  under the persistent `pgdata` volume and the DB then refuses to boot.
  → Pin `paradedb/paradedb:<ver>-pg<XX>@sha256:…`; treat major upgrades as
  dump/restore migrations. Same for the other floating images (below).
- [x] **Cloudflared: hardcoded host path, always-on public tunnel.**
  `docker-compose.yml:121-125` bind-mounts `/home/sacram/.cloudflared/<uuid>.json`
  and fixes `user: "1000:1000"`; `cloudflared.yml` commits tunnel UUID.
  Breaks on any other host; exposes frontend+API publicly by default.
  → Credentials via `${CLOUDFLARED_CRED_FILE:?}`/docker secret, move the service
  behind a Compose profile, pin the image.

## P2 — Medium

### Backend

- [x] **Rate limiters: unbounded growth, proxy-IP keying, no tests.**
  `ApiRateLimiter`/`LoginRateLimiter` keep per-key deques forever; keys come
  from `req.getRemoteAddr()` with no trusted-proxy handling (behind the
  frontend proxy everyone shares one bucket); no limits on refresh, uploads,
  listing create, search, or the public geo proxy (`GeoService` cache unbounded,
  `:29,74,118` — Nominatim quota abuse). No `429` assertions anywhere in tests.
  → Bounded TTL cache (Caffeine), trusted-proxy config, limits for refresh/geo/
  uploads, real limiter tests.
- [x] **Actuator details public.** `application.yml:38` `show-details: always`
  + unauthenticated `/actuator/health|info` (`SecurityConfig.java:51`).
    → `when-authorized`/`never`, restrict endpoints.
- [x] **Error contract leaks/breaks.** `GlobalExceptionHandler.java:41-45`
  `printStackTrace(System.out)` instead of SLF4J; no handlers for malformed
  JSON, type mismatch (`/listings/abc`), missing params, oversized multipart
  (Tomcat's 5 MB limit fires before the service check → 500); auth entry point
  returns empty 401/403 bodies, breaking the documented `{code, messageCs}`.
  → Log via SLF4J; map the above to 400 `VALIDATION_ERROR`; JSON error bodies.
- [x] **Moderation decisions not state-guarded.** `ModerationService.decide:61-75`
  never checks the report is still `open` (approve→remove flips silently);
  `report:30-43` accepts nonexistent target IDs; chat takedown is a no-op that
  still marks the report `removed`. → Require `open` (conditional update),
  validate targets, actually hide chat content.
- [x] **Check-then-act races are systemic.** Favorites, reviews, disputes,
  price-drop notifications (`FavoriteService:69`, `ReviewService:33`,
  `DisputeService:40`, `NotificationService:89`) all check-then-insert against
  unique indexes — losers get generic 409, and a notification race rolls back
  the seller's price update. `ChatService:42-48` catches
  `DataIntegrityViolationException` around `save()`, but JPA surfaces it at
  flush/commit — after the catch. → Translate conflicts at the transaction
  boundary per endpoint / upsert.
- [x] **Vault/KEK hazards.** Plain-HTTP Vault by default (`application.yml:51`)
  sends AppRole secret over the docker net; `VaultTransitKekProvider:145-160`
  hand-parses JSON by concatenation/`indexOf` (no escaping; negative expiry at
  `:65`); `LocalFileKekProvider:42` "wraps" by returning the plaintext DEK, so
  DEGRADED mode stores plaintext DEKs in DB; legacy migration previously
  routed binary ID docs through a UTF-8 `String` and treated any decrypt
  failure as "was plaintext". → Real JSON library, prod profile refuses
  DEGRADED, fail loudly on undecryptable docs, document HTTPS/private-net
  exception. Done: legacy migration removed.
- [x] **DAC7 CSV injection + corruption.** `Dac7Service.esc:194-196` replaces
  `;` (corrupting names) and doesn't neutralize leading `= + - @` (spreadsheet
  formula injection when an admin opens the export); XML escaper (`:199-202`)
  doesn't strip invalid XML control chars; exports built as whole strings.
  → OWASP CSV-injection prefixing, proper quoting, strip XML-invalid chars, stream.
- [x] **N+1 queries + unbounded list endpoints.** (Batch queries for feed/favorites/search/transactions; legacy migration scans in pages. Remaining unbounded lists — conversations/favorites-mine/verifications — are admin- or user-scoped and left as-is.) `ListingService.toMap:298-314`
  (user+images per listing), `SearchService.imagesFor:208-218`,
  `TransactionService.mine/toMap:144-177` (all txns × 2 queries, no paging),
  `/chat/conversations`, `/favorites/mine`, `/admin/verifications`.
  → Batch-fetch, cursor-paginate. Legacy migration scan was paged, then
  removed once migration completed.
- [x] **Request DTOs largely unbounded.** (Bounds mirrored on create DTOs; `fail-on-unknown-properties` intentionally stays lenient for client compatibility.) `SellerInfoRequest` (`Dtos.java:18-21`)
  has no `@Size`; `ListingCreate`, `ReviewCreate.text`, `ReportCreate.reason`,
  `displayName` lack caps that `ListingUpdate` has; `fail-on-unknown-properties:
  false` (`application.yml:30`) silently hides client typos. → Mirror update
  constraints onto create DTOs; consider failing on unknown properties.
- [x] **Validation/category rules drift across three codebases.** (Server-canonical IBAN mod-97, DOB and DTO bounds done; Android `Validate` aligned to generic IBAN + DOB + full profile checks. Categories remain a client-curated list by design.) Web caps price
  at 100M, checks DOB≥15y/person-name charset, any-country IBAN
  (`validation.ts:32-37,55-65,73-82`); Android `Validate.kt` has none of that
  and is CZ-IBAN-only, `AccountActivity.kt:116` validates only IBAN; backend
  `Dtos.java` enforces almost nothing. Categories hand-duplicated
  (`options.ts:2-12`, `SearchFragment.kt:202-217`, `SellFragment.kt:238`), and
  backend doesn't validate category/condition against any allowlist at all.
  → One canonical rule set enforced server-side, mirrored by both clients.
- [ ] **Type drift vs backend.** (Web types fixed: Consent optionals, upload response. Android still parses raw `JsonObject` — typed models deferred; mitigated by `BazarApiTest` contract tests and `CatalogTest`, which pins category/condition/sort/consent codes to the web and backend values; the interest-count key guessing in `DetailActivity` was removed in favour of the single `interestCount` key.) `types.ts:273-278` `Consent{id,createdAt}` vs
  export omitting `id` and POST omitting `createdAt`; `api.ts:142` types ID
  upload response as `VerificationState` but backend returns `{status:"ok"}`;
  Android `BazarApi.kt` is all `JsonObject` + manual key strings.
  → Align DTOs; typed Android models or contract/shape tests.

### Frontend / Android

- [x] **Partial publish creates orphans + duplicates.**
  `Sell.tsx:204-208`/`EditListing.tsx:122-125`: listing is created `active`,
  photos upload sequentially — a mid-loop failure + retry creates a second
  listing. Draft key isn't per-user and never cleared when emptied
  (`Sell.tsx:57,132-137`) — drafts leak across accounts on a shared browser.
  → Upload-first or idempotency key + resume; clear draft on empty; namespace
  draft per user.
- [x] **"My listings" silently capped.** `Account.tsx:99-102` derives them from
  `feed(50)` filtered by `sellerId` — older/completed listings vanish.
  → Dedicated paged endpoint (export already returns listings but unused here).
- [x] **Search ignores header-query changes while mounted.**
  `Search.tsx:67-82`: effect syncs only `q/category` state, `run()` fires once
  on mount; searching from the header while already on `/hledat` updates the
  input, not the results. → Derive from `useSearchParams`, drop eslint-disables.
- [x] **Alerts polling is an N+1 storm.** `alerts.tsx:65-96,111-118`: every 20 s,
  per conversation sequentially `messages` + `profile` + `listing`, no
  in-flight guard/abort/backoff. Chat shows only newest ≤20 messages, no
  load-older (`Chat.tsx:75-94`). → Server-side unread-summary endpoint,
  batching, overlap guard, cursor paging in UI.
- [x] **Permanent module caches go stale / cache failures.**
  `widgets.tsx:7-32` rating/badge caches never invalidated; `Chat.tsx:10-39`
  caches fallback `#id` names forever after a transient failure;
  `interest.tsx:8,41-43` never expires. → TTL + invalidate on mutation; don't
  cache failures.
- [x] **Android Sell spinner stuck + main-thread full-file reads.**
  `SellFragment.kt:146,154,172,199-218`: progress hidden only on
  network-failure/success — a 422 toasts but spins forever; photos `readBytes()`
  on the UI thread before the 5 MB check (same in `AccountActivity.kt:146`).
  → Hide spinner in `settle()`/both paths, disable button while busy,
  size-check via cursor, stream off the main thread.
- [x] **Android re-creates `BazarClient` per screen** (~19 sites, new
  OkHttp+Retrofit each; `MoreFragment.kt:55,78` on every save/`onResume`;
  adapters cache stale `baseUrl()`, `FeedFragment.kt:104`).
  → Singleton client from `applicationContext`.
- [x] **Android images never send `Authorization`.** `ImageLoader.kt:89-120`:
  bare `HttpURLConnection`, full `readBytes()` before decode/downscale.
  Completed-listing images 404 for strangers on web too unless fetched with
  token (`api.ts:265-285`) — Android just shows silent placeholders.
  → Token supplier (+401 refresh), cap bytes before decode.
- [x] **Accessibility gaps.** (Web done: field ARIA wiring, star semantics, focus-trapped dialogs. Android done: image content descriptions; form labels linked to their fields via `android:labelFor`, spinners without a visible label have `contentDescription`; search/chat fields keep their hint as the accessible name.) Dialogs/lightbox without focus trap or
  focus-return (`QuickView.tsx:23-43`, `ListingDetail.tsx:441-483`); form
  fields without `id`/`aria-describedby`/`aria-invalid` (`Field.tsx:48-161`);
  stars are bare text glyphs (`widgets.tsx:52-60`); Android thumbnails/gallery
  views lack `contentDescription`, inputs are hint-only labels.
  → Focus management, ARIA wiring, `role="img"` labels, Android descriptions.
- [x] **No frontend tests; Android tests bypass the risky parts.** (Web Vitest suites added: api refresh/download/revoke, alerts mapping, TTL cache, validation, Deals withdraw modal, Search URL sync, Sell draft keys, toast. Android done: authenticator + server-URL tests; 127 JVM unit tests incl. catalog codes vs web/backend, dates, drafts; 21 Espresso/instrumentation tests — login form validation, guest navigation and protected tabs, rotation state, local stores. Accepted gap: server-backed screens and `ImageLoader` network path are not UI-tested — see README § Testování.)
  `frontend/package.json` has no test runner at all (refresh race, favs merge,
  validation untested). `BazarApiTest.kt:30-35` builds Retrofit *without* the
  auth interceptor; no instrumentation tests despite `testInstrumentationRunner`.
  → Vitest+Testing Library for api/auth/validation; interceptor/authenticator
  tests via MockWebServer; a few Espresso smokes.

### Infrastructure

- [x] **Insecure compose defaults disagree with `.env.example`.**
  `docker-compose.yml:12,88` defaults to ports `5432`/`8080`, `.env.example`
  and docs say `5433`/`8081`, frontend build-arg defaults to `localhost:8081`
  (`:103`) — without `.env` the browser calls 8081 but the backend publishes
  8080. → Align defaults (or make them required).
- [x] **Floating images everywhere, no digests.** (Compose + Dockerfiles + Testcontainers pinned by digest; `mvnw.sh` Maven image pinned in the mvnw commit below.) `paradedb:latest`,
  `cloudflare/cloudflared:latest`, `hashicorp/vault:1.18` (patch-floating),
  `maven:3.9-…`/`eclipse-temurin:17-jre`, `node:20-alpine` (Node 20 EOL
  2026-04), `nginx:alpine`, unpinned Maven in `mvnw.sh:19`.
  → Pin minor+digest (Dependabot/Renovate), Node 22 LTS.
- [x] **Root containers.** (Backend appuser, frontend nginx-unprivileged, Vault server drops to `vault` user via su-exec; DB entrypoint still starts as root by design and drops itself.) No `USER` in backend/frontend Dockerfiles (nginx
  master runs as root); Vault entrypoint replaces the upstream
  privilege-dropping entrypoint and starts `vault server` as root
  (`vault-config/entrypoint.sh:26`). → Non-root users (`nginx-unprivileged`),
  drop privileges in the Vault script.
- [ ] **Vault single-share init + file storage; backup story incomplete.** (Backup of `vault-data`+`vault-secrets` documented in README; Shamir 3-of-5 / auto-unseal still deferred.)
  `-key-shares=1 -key-threshold=1` (`entrypoint.sh:41`), file backend
  (`vault.hcl:5-6`). Docs back up `pg_dump` + unseal key only — losing the
  `vault-data` volume loses the KEK even with the unseal key.
  → Shamir 3-of-5 or auto-unseal; back up `vault-data`+`vault-secrets`
  (encrypted) together; document a restore drill.
- [x] **AppRole secret-id never expires.** (Now `secret_id_ttl=8760h` + documented yearly rotation; existing secret IDs keep their old TTL until rotated.) `vault-config/entrypoint.sh:139-145`
  sets token TTLs but no `secret_id_ttl`/CIDR bounds, and generates credentials
  only if the file is absent — a never-expiring secret in a plaintext volume.
  → `secret_id_ttl`, rotation, response-wrapping.
- [x] **Builds skip tests; brittle jar copy.** `backend/Dockerfile:6`
  `mvn package -DskipTests`; `:10` `COPY …/target/*.jar` breaks if more than
  one jar appears. → Run tests in CI before image build; pin the exact jar.
- [x] **`backend/mvnw.sh` mounts the Docker socket + host network for every run**
  (`:11,14`) — root-equivalent even for unit tests; despite the name it is not
  a Maven wrapper; `DOCKER_API_VERSION=1.44` hard-pinned (`:17`).
  → Split unit script (no socket/network), or adopt a real wrapper.
- [x] **No resource/log limits or hardening.** No `mem_limit`/resources,
  `logging`, `cap_drop`, `read_only`, `no-new-privileges` in compose (only
  Vault's `IPC_LOCK`, which is correct). Unbounded JSON logs can fill the disk.
  → Per-service limits + log rotation; `cap_drop: [ALL]` (Vault keeps `IPC_LOCK`).
- [x] **DB/backend ports published on all interfaces.** `docker-compose.yml:12,88`
  bind `0.0.0.0`. Host needs DB only for dev convenience.
  → Bind `127.0.0.1:` for db/backend.
- [ ] **Secrets via compose `environment:`** (Deferred: `_FILE` secrets — acceptable on a single-host Docker setup; revisit for multi-host deploys.) (`docker-compose.yml:65-83`) are
  visible in `docker inspect`; Vault itself is HTTP-only (`vault.hcl:9-14`,
  fine on the internal docker net, must never be exposed).
  → `_FILE` secrets; TLS/auto-unseal for any non-dev deployment.

## P3 — Low / neatpicks

- [x] **Marking someone else's notification read returns fake success.** `NotificationService.java:58-63`:
  marking someone else's notification read returns `{read:true}` (affected-row
  count ignored). → 0 rows = 404.
- [x] **Badge semantics punish the review victim.**
  `DisputeService.upheldAgainst:117-119` counts disputes *filed by* the seller
  that were upheld; `UserService.java:68,71` requires 0 for `trustedSeller`/
  `cleanRecord` — a seller who successfully disputes a bogus review loses both
  badges (codified in `ReviewDisputeIT.java:150-164`). Decide explicitly and
  align code/docs/test.
- [x] **CORS over-broad for a Bearer API.** `SecurityConfig.java:63-68`
  `allowCredentials(true)` + `allowedHeaders("*")` (origins are explicit, so
  not wide-open). → Drop credentials, whitelist `Authorization`/`Content-Type`.
- [x] **Dead code.** (Backend + web + Android done: `rewrap`, `dac7StatusFor`, unused repository methods, `AuthenticationManager` bean, duplicate `vite.config.js`, unused `SellerBadge`/`vDisplayName`/`Logo compact`, Android `health()` removed, brand bar extracted to `brand_bar.xml`.) Empty `if` in `JwtFilter.java:32-34`; never-exercised
  `AuthenticationManager` bean / `CustomUserDetailsService.loadUserByUsername`;
  `KekProvider.rewrap` has no production caller — only its test;
  `SellerService.dac7StatusFor:165` and ~8 unused repository methods
  (`countByListingId`, `countByStatusAndCategory`, …); `currentUserId`/
  `optionalId` duplication. Web: unused `SellerBadge`/`vDisplayName`,
  duplicate `vite.config.js` ≈ `vite.config.ts` (only `.ts` is typechecked),
  Android `BazarApi.health()` never called, `Logo({compact})` never used,
  `activity_main.xml` hand-duplicates `upper_nav.xml` instead of `<include>`.
  → Delete, or wire `rewrap` into a real KEK-rotation admin flow.
- [x] **`alert()/confirm()/prompt()` everywhere (31 calls).** Blocking,
  unstyleable, poor mobile/a11y UX, inconsistent with in-page `ErrorBox`.
  (`ListingDetail.tsx:136,199,216`, `Home.tsx:48`, `ImagePicker.tsx:50`,
  `Admin.tsx:339`, …) → Toast/inline errors + modal confirm components.
- [x] **Own-profile rating hardcoded to zero.** `Profile.tsx:151` renders
  `<Stars rating={0}/>` under "Vaše hodnocení:" instead of the fetched rating.
  Android `DetailActivity.kt:218-224,307-308` fires `loadRating` twice after a
  reply and appends to seller text, duplicating "★…".
- [x] **Misc UX gaps.** (Web done: all listing thumbs, image-error placeholder, recent-list already capped at 8 in code, export/delete error handling, guest consent syncs after login.)
  - [x] Android guest favorites parity with web (guest → login merge) — in Android commit. Android guest favorites unsupported vs web guest→login
    merge; Android submit buttons not disabled while busy (double submits,
    `AuthActivity.kt:61-125`); listing thumbs capped at 4 of up to 10 photos
    (`ListingDetail.tsx:282`); `ListingImage.tsx:33` swallows load errors;
    recent-ids never pruned (`recent.ts:14-22`); account export/delete have no
    error handling (`Account.tsx:172-187`); consent choice by a guest is never
    synced to the backend after login (`ConsentBanner.tsx:14-23`).
- [x] **Brittle healthchecks.** Frontend greps HTML for `poslitodal`
  (`docker-compose.yml:111`) — breaks if `<title>` changes; backend check relies
  on `wget` that the Dockerfile never installs (works by luck in the current
  Temurin base); cloudflared has no healthcheck at all.
- [x] **Docker/dev-script practices.** Backend `entrypoint.sh:24` *sources*
  `/vault/secrets/approle.env` as shell (executes file contents in the
  entrypoint) and only polls for existence (`:16`). → Parse as `KEY=VALUE`.
- [ ] **Test quality.** (Done since: ParadeDB pinned by digest, page-2 contents asserted, geo/rate-limit/refresh tests added. Remaining: ITs still share one DB/static admin per JVM.) All ITs share one static Testcontainers DB + static admin
  account (`AbstractIntegrationTest.java:38-46,159-169`); several assertions
  are presence-only (`has("nextCursor")` true even when null, `CoreApiIT.java:209`)
  and search tests never follow a cursor — which is how the pagination bug
  survived. Geo and rate-limiting have no tests. (No fake `assertTrue(true)`
  found; the ITs are substantially real.) → Pin the ParadeDB test image tag,
  assert page-2 contents, add geo/rate-limit/refresh-expiry tests.
- [x] **Release hygiene.** Android `targetSdk/compileSdk 34`,
  `isMinifyEnabled=false`, no signing config (`app/build.gradle.kts:13,21`);
  frontend base image floats Node 20 (EOL). → Bump target SDK, minify+sign via
  env/CI secrets, pin bases.
- [x] **Historical comments in applied migrations** (`V1__init.sql:1` "dle
  design_doc.pdf kap. 4") now point at a deleted file. **Leave them** — editing
  an applied migration changes its Liquibase checksum and breaks existing DBs.
  (Java comments referencing design_doc were updated to point at `README.md`.)

---

## Already fixed by the documentation unification (2026-12-11)

The scattered docs (`README.md` + `docs/01–07` + `frontend/android/README.md`
+ `TODO/*.typ|*.pdf` + `design/design_doc.pdf`) were merged into the single
  `README.md`. Corrections made along the way — do not re-file:

- Endpoint count 68 → **73** handler methods; added the missing
  `/admin/encryption/*` endpoints to the API reference.
- Test counts 85 + 61 → **118 unit + 62 IT** (Android 38 was correct);
  envelope-crypto test classes added to the test chapter; JaCoCo numbers
  marked as pre-V11 historical (re-measure — see P3 test quality).
- "PostgreSQL 16" → unpinned ParadeDB, currently PG 18.6 (pinning is P1 above).
- TailwindCSS 4 → **3** (per `package.json`).
- Encryption described as single `TAX_ENCRYPTION_KEY` in docs 01–03 → envelope
  DEK/KEK everywhere; `id_doc_bytea` listed as unencrypted → corrected
  (encrypted since the V11 migration).
- Architecture diagram now shows Vault (Transit) and optional cloudflared.
- Migrations table extended with V11; "next migration" example bumped to V12.
- False dev-server claims fixed: no Vite proxy exists, root `.env` is not read
  by Vite dev (API falls back to `http://localhost:8081`).
- DSA citation 2022/2063 → **2022/2065**; stray CJK characters, "Modrace",
  "zprády" and manual typos (`systech`, `Ohnotit`, …) fixed; nonsense
  troubleshooting row dropped.
- Demo-account passwords previously printed in `TODO/projekt_popis.typ` were
  **not** carried over into the unified doc (rotation is in P0 above).
- `application.yml` and Java comments pointing at deleted doc files updated
  to reference `README.md` sections.

## Android polish before submission (2026-12-28) — done, do not re-file

- All user-facing texts moved from Kotlin and layouts to `res/values/strings.xml`
  (~580 strings); `Validate` returns a string-resource `Problem` instead of Czech
  text, `Catalog` keeps API codes in code and labels in resources.
- Czech plural forms via `<plurals>` (stars, photos, favourites, unread messages,
  open disputes); numeric format arguments use `%d` (Lint `StringFormatMatches`).
- Form labels linked to inputs with `android:labelFor`; label-less spinners have
  `contentDescription` (TalkBack).
- State kept across rotation / process death on all forms, chat, search and gallery.
- Typos „Ohnotit prodejce“, „Prodejovat“, „Název je povinné“ fixed.
- **Still open:** release default server URL is the emulator address
  `http://10.0.2.2:8081` until a public URL exists (one line via
  `buildConfigField` for the release build type).

## Verified OK (no action)

- No SQL injection found: search binds parameters, sort column from an
  allowlist (`SearchService.java:53-58,91-102`).
- Passwords BCrypt(12) (`SecurityConfig.java:36`); `npm ci` with lockfile.
- Frontend: no `console.*`, no `any`/`dangerouslySetInnerHTML`.
- Android: `allowBackup=false`; no `Log.*` calls.
- Live stack health 2026-12-11: all compose services healthy, Vault
  unsealed, legacy migration completed (23 fields, 0 failed), public tunnel
  endpoints return 200.

## GDPR/DAC7 hardening (2026-12-30) — implemented

- Email stored encrypted (`email_enc`) with HMAC-SHA256 blind index (`email_bidx`, versioned keys); legacy plaintext column cleared by startup migration.
- KYC documents moved from `seller_tax_profile.id_doc_bytea` to a separate encrypted DB table `kyc_documents.content_enc` (envelope AES-256-GCM), served only via audited COMPLIANCE endpoint. Object storage was removed as unnecessary infrastructure (V24).
- Roles `SUPPORT`/`COMPLIANCE`/`FINANCE`/`ADMIN` in `user_roles`; JWT carries roles; role changes bump `auth_version`; endpoint + UI separation.
- `audit_log` append-only, enriched metadata, and sensitive reads/decrypts/export/KYC access logged.
- DAC7 archive (`archive.dac7_sellers`, `archive.dac7_sales`) encrypted with per-tax-year cohort keys; `Dac7Service` reads only archive; deletion archives then purges all non-DAC7 data; retention destroys cohort keys after 10 years (configurable).
- Retention job deletes post-sale photos/chats after 90 days (configurable) and expired transactions; GDPR export has no row cap, includes received messages, conversations, reservations, disputes; processing restriction flag implemented.
- Infra: runtime DB role `bazar_app` (no DDL), DB port unpublished, nginx IP masking, trusted Docker network + TLS edge, encrypted-volume deployment requirement, Vault KEK auto-rotation. (Object storage service removed.)
