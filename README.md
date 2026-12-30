# PosliToDal — C2C bazar

Webová a mobilní aplikace pro prodej použitého zboží mezi lidmi. Jedno REST API
obsluhuje web i Android klienta. Systém rozlišuje role **prodejce**, **kupce**
a **administrátora** a je navržen tak, aby šel provozovat v souladu s českou
a evropskou legislativou (spotřebitelská práva, ověřování obchodníků, daňové
výkazy DAC7, GDPR).

> **Tento dokument je jediná dokumentace projektu.** Nahradil dřívější soubory
> `README.md` (krátký přehled), `docs/01–07`, `frontend/README.md`,
> `android/README.md` a pracovní podklady v `TODO/` (Typst + PDF); původní
> znění zůstává v historii gitu. Známé problémy, dluhy a nápady k řešení drží
> [TODO.md](TODO.md).

## Obsah

1. [Přehled a rychlé spuštění](#1-přehled-a-rychlé-spuštění)
2. [Architektura](#2-architektura)
3. [REST API](#3-rest-api)
4. [Databáze](#4-databáze)
5. [Testování](#5-testování)
6. [Uživatelská příručka](#6-uživatelská-příručka)
7. [Nasazení](#7-nasazení)
8. [Nařízení a shoda s legislativou](#8-nařízení-a-shoda-s-legislativou)
9. [Zadání, návrh a stav implementace](#9-zadání-návrh-a-stav-implementace)

## 1. Přehled a rychlé spuštění

### Obsah repozitáře

| Cesta | Obsah |
|---|---|
| `backend/` | Spring Boot 3 REST API (Java 17), PostgreSQL + Liquibase |
| `frontend/` | Webový klient (React 19 + TypeScript + Vite + TailwindCSS, Leaflet) |
| `android/` | Nativní Android klient (Kotlin + Retrofit) |
| `design/` | Návrhové mockupy (HTML) a logo |
| `img/` | Screenshoty a loga |
| `vault-config/` | Konfigurace a entrypoint HashiCorp Vaultu |
| `docker-compose.yml` | Nasazení celé soustavy včetně health checků |
| `cloudflared.yml` | Konfigurace Cloudflare tunelu |
| `TODO.md` | Známé problémy, dluhy a plánované práce |
| `zadani_c2c_bazar.odt` | Zadání semestrální práce (vstupní podklad, ne dokumentace projektu) |

### Rychlé spuštění

```bash
cp .env.example .env          # povinné — doplňte POSTGRES_PASSWORD, APP_DB_PASSWORD,
                              # JWT_SECRET, EMAIL_BLIND_INDEX_KEYS (bez nich compose odmítne start)
docker compose up --build -d
docker compose ps                  # všechny služby healthy
curl http://localhost:8081/health  # {"status":"UP","db":"UP"}
```

Vault se při prvním startu **inicializuje a nastaví sám** (transit klíč +
AppRole) — unseal/root klíče se ukládají do named volumu `vault-secrets`
a AppRole credentials do `vault-approle` (oba mimo repozitář).
Žádný ruční setup skript není potřeba. Podrobnosti viz kapitola
[Nasazení](#7-nasazení) a [Šifrování citlivých údajů](#šifrování-citlivých-údajů-envelope-schéma-dekkek).

Doporučené produkční hodnoty v `.env`:

```bash
#   JWT_SECRET            – nejméně 32 bajtů (např. openssl rand -hex 32)
#   EMAIL_BLIND_INDEX_KEYS – "1:<base64 32B>" (např. printf '1:'; openssl rand -base64 32)
#   POSTGRES_PASSWORD / APP_DB_PASSWORD – silná hesla
```

Databáze, backend ani Redis nejsou publikované do sítě; veřejně je
dostupný jen frontend přes TLS 1.3 tunel (`cloudflared`). Data PostgreSQL
a Vaultu musí být na šifrovaném disku/volume (LUKS nebo cloudové
šifrování disku) – viz kapitola Nasazení.

Web běží na <http://localhost:3000>, API na <http://localhost:8081>.

### Šifrování citlivých dat (DEK/KEK + Vault) — stručně

Daňový profil (`seller_tax_profile`, včetně kopie dokladu totožnosti) se šifruje
dvouúrovňovou **envelope kryptografií**: data šifruje DEK (AES-256-GCM), DEK je
uložen jen jako zabalený (`wrapped_dek`) v DB a KEK (master key) žije v **HashiCorp
Vault Transit** — aplikaci se nikdy nezobrazí v čisté podobě.

- Služba `vault` se při prvním startu sama inicializuje, odomkne a nastaví
  transit klíč i AppRole s minimálními právy (`vault-config/entrypoint.sh`).
- AppRole credentials si backend načte ze sdíleného volumu `vault-approle`
  (`backend/entrypoint.sh`) — nic se musí zapisovat do `.env`.
- **Záloha:** unseal klíč uložte mimo repo (heslový správce/trezor):
  `docker exec bazar-vault cat /vault/secrets/unseal.key`. Bez něj ztrácíte
  přístup k zašifrovaným datům nevratně.
- Správa klíčů pro administrátory: `GET /admin/encryption/status`,
  `POST /admin/encryption/rotate-dek`.

Plný popis viz kapitola [Nařízení a shoda s legislativou](#8-nařízení-a-shoda-s-legislativou).

### Funkce

**Katalog** — vystavení inzerátu s až 10 fotografiemi, fulltextové hledávání
(BM25 i část slova), filtry podle kategorie, ceny a polohy (okruh v km), mapa
Leaflet, chytré doplňování formuláře a náhled před publikací.

**Komunikace a rezervace** — rezervace jedním kliknutím, chat 1:1 navázaný na
inzerát v reálném čase (WebSocket), strukturovaná nabídka vlastní ceny
s přijetím prodejcem (změna ceny inzerátu + rezervace kupci), přiřazení
rezervace vybranému zájemci, systémové zprávy „Dokončeno“ v chatu a upozornění
na zlevnění uložených inzerátů.

**Hodnocení** — oboustranné hodnocení po dokončení obchodu (kupující hodnotí
prodejce, prodejce kupujícího), veřejná odpověď, námitka proti neférovému
hodnocení a odznaky odvozené z reálné historie obchodů.

**Administrace a legislativa** — moderační fronta s náhledem na nahlášený
obsah včetně přepisu chatu, námitky, ověřování obchodníků, audit log, daňové
výkazy DAC7 (CSV/XML), export a smazání dat (GDPR) a právo spotřebitele na
odstoupení od smlouvy.

### Testy — stručně

```bash
./backend/mvnw.sh test     # 225 unit testů (JUnit 5 + Mockito)
./backend/mvnw.sh verify   # + 98 integračních testů (Testcontainers/PostgreSQL)
cd frontend && npm test && npm run build   # Vitest jednotkové testy + kontrola typů + produkční build
cd android && ./gradlew :app:testDebugUnitTest   # 127 unit testů
cd android && ./gradlew :app:connectedDebugAndroidTest   # 21 UI testů (běžící emulátor)
```

Podrobnosti viz kapitola [Testování](#5-testování).

## 2. Architektura

### Přehled

Aplikaci tvoří tři komponenty, databáze a HashiCorp Vault (volitelně
Cloudflare tunel pro veřejný přístup):

```
                    ┌──────────────┐        ┌──────────────┐
   prohlížeč ──────▶│   frontend   │        │    android   │◀──── telefon
                    │ React + TS   │        │ Kotlin       │
                    │ nginx (dist) │        │ Retrofit     │
                    └──────┬───────┘        └──────┬───────┘
                           │  HTTPS / JSON         │
                           └───────────┬────────────┘
                                       ▼
                            ┌─────────────────────┐      ┌──────────────────┐
                            │      backend        │─────▶│      Vault       │
                            │ Spring Boot 3 (Java)│transit│  KEK (Transit)   │
                            └──────────┬──────────┘      └──────────────────┘
                                       ▼
                            ┌─────────────────────┐
                            │ PostgreSQL/ParadeDB │
                            │  ParadeDB image     │
                            │  BM25 + earthdist.  │
                            └─────────────────────┘
```

Volitelně stojí před frontendem a backendem Cloudflare tunel (`cloudflared`,
viz kapitola Nasazení). Web i mobil volají **stejné** REST API — je to jediný zdroj pravdy pro data
i pravidla. Rozhodnutí (vlastnictví, role, reportovatelnost, lhůty) se
vyhodnocují výhradně na serveru; klienty je jen zobrazují.

### Backend

Package `cz.bazar`, Java 17, Spring Boot 3.2.5.

#### Vrstvy

```
controller/  HTTP, validace vstupu (@Valid), mapování na odpovědi
service/     obchodní logika, vlastnictví, role, výpočty
repository/  Spring Data JPA (+ @Query pro agregace a geo dotazy)
domain/      JPA entity (14) mapující tabulky
dto/         záznamy pro vstup/výstup s Bean Validation
security/    JWT, filtry, rate limiting
crypto/      AES-GCM + envelope DEK/KEK (Vault Transit) pro daňový profil
config/      Spring Security, CORS, properties
scheduler/   roční výpočet DAC7
```

#### Klíčová rozhodnutí

- **Žádné ORM vazby mezi entitami.** Vztahy jsou cizí klíče (`Long`) a integrity
  hlídá databáze. Umožňuje to mít kontrolovaný DDL v Liquibase místo
  schématu generovaného Hibernate.
- **Schema vlastníkem je Liquibase**, `ddl-auto: validate` slouží jen jako
  pojistka proti rozdílu mezi entitou a tabulkou.
- **Každý zápisový endpoint kontroluje vlastnictví a roli** na serveru
  (`ChatService`, `ListingService`, `TransactionService`, `ReviewService`).
- **Chyby jsou jednotné**: `{code, messageCs}` — strojový kód i česká hláška,
  kterou klient zobrazí přímo.

#### Bezpečnost

| Opatření | Implementace |
|---|---|
| Hash hesel | bcrypt, 12 kol (`SecurityConfig.passwordEncoder`) |
| Přihlášení | JWT access 15 min + refresh 30 dní (`JwtService`) |
| Citlivé údaje | AES-GCM 256 v `seller_tax_profile`; KYC dokumenty šifrovaně v samostatné tabulce `kyc_documents` (bez plaintextu v DB); e-maily šifrované + HMAC-SHA256 blind index |
| Role | `SUPPORT`, `COMPLIANCE`, `FINANCE`, `ADMIN` (`user_roles`); každá role vidí jen své sekce, změna role okamžitě zneplatní tokeny |
| Audit | `audit_log` je append-only; každé čtení/stažení citlivých dat a export se audituje (aktér, role, účel, pole) |
| Retence | Denní job maže fotky/chat 90 dní po prodeji; DAC7 archiv + KYC se po 10 letech kryptograficky zničí (destroy DEK) |
| Blokace účtu | `users.blocked_at` — okamžité odmítnutí i s platným access tokenem (oprávnění se při každém požadavku ověřuje proti DB, ne podle claimu v tokenu) |
| Ochrana API | rate limiting na zápisy, `HttpStatusEntryPoint` (401 bez tokenu) |
| Hlavičky | CSP, `Referrer-Policy: no-referrer`, `X-Content-Type-Options` |
| CORS | povolené originy z `CORS_ORIGINS`, bez wildcardu |
| SQL | výhradně vázané parametry (`:name`), žádné skládání řetězců |

Soukromí polohy: přesné souřadnice se ukládají jen když je prodejce výslovně
pošle. Veřejné profily ani výkazy DAC7 souřadnice neobsahují.

### Frontend

React 19 + TypeScript 5 (strict) + Vite 8 + TailwindCSS 3, mapa přes Leaflet.

#### Struktura

- `src/api.ts` — jediný HTTP klient. Automaticky obnoví vypršelý access token
  jedním retry, jinak vyčistí relaci. Chyby převádí na `ApiError` s českou hláškou.
- `src/types.ts` — typy odpovědí API; změna tvaru na serveru se projeví chybou
  v `tsc`.
- `src/auth.tsx` / `src/alerts.tsx` — kontexty relace a oznámení.
- `src/components/` a `src/pages/` — UI a obrazovky.

Kontrola typů je součástí `npm run build` (`tsc -b`), takže chyba typu
zastaví build.

### Android

Kotlin 2 + Retrofit 2 + OkHttp, minimální rozhraní frameworku (XML layouty,
žádné knihovny na ukládání stavu).

- `api/BazarApi.kt` — 1:1 se serverem.
- `util/J.kt` — odolné čtení JSON (chybějící nebo `null` pole nikdy neshodí).
- `util/Validate.kt` — stejná pravidla validace jako web, sdílená s testy.

Adresa servera jde přepsat v aplikaci (`Více → Adresa serveru`); výchozí
`http://10.0.2.2:8081` odpovídá hostiteli z pohledu emulátoru.

### Datový tok příkladu: zlevnění inzerátu

1. Prodejce v editačním formuláři sníží cenu (`PUT /listings/{id}`).
2. `ListingService.update()` zjistí pokles a volá
   `NotificationService.notifyPriceDrop(listing, old, new)`.
3. Ta najde všechny, kdo mají inzerát v oblíbených, přeskočí prodejce
   a duplikáty (unikátní index na `(user_id, listing_id, new_price_czk)`
   pro nepřečtené) a vloží řádek do `notifications` — vše v jedné transakci.
4. Klient při dalším načtení získá `GET /notifications`, zobrazí odznak
   v hlavičce a v seznamu *Upozornění*.

Pokud by krok 3 selhal, rollback by zrušil i samotné snížení ceny — upozornění
a změna ceny jsou buď obojí, nebo nic.

### Role a oprávnění

| Akce | Host | Kupce | Prodejce | Administrátor |
|---|:--:|:--:|:--:|:--:|
| Prohlížet katalog, hledat, detail | ✓ | ✓ | ✓ | ✓ |
| Uložit do oblíbených | localně | ✓ | ✓ | ✓ |
| Vložit inzerát | — | ✓ | ✓ | ✓ |
| Rezervovat, nabídnout cenu, chat | — | ✓ | ✓ | ✓ |
| Hodnotit prodejce | — | ✓ | — | ✓ |
| Odpovědět / ohradit se proti hodnocení | — | — | ✓ | ✓ |
| Dokončit / zrušit obchod | — | účastník | účastník | ✓ |
| Odstoupit od smlouvy | — | ✓ (u obchodníka) | — | ✓ |
| Vložit daňový profil, nahrát doklad | — | ✓ | ✓ | ✓ |
| Moderační fronta, námitky, audit, DAC7 | — | — | — | ✓ |

Oprávnění se nekontrolují v klientovi — server každý požadavek ověří
(`SecurityConfig` + kontrola vlastnictví v jednotlivých službách).

### Frontend — příkazy a struktura

Běží jako statický build za nginx; API volá relativně přes `/api` (nginx proxy na backend, stejný origin — funguje i za Cloudflare tunelem). Absolutní `VITE_API_URL` přepíše cílovou adresu buildu i dev proxy.

### Příkazy

```bash
npm install        # instalace závislostí
npm run dev        # vývojový server na :5173 (/api proxy na VITE_API_URL, výchozí http://localhost:8081)
npm run typecheck  # kontrola typů (tsc, bez emitování)
npm run build      # typecheck + produkční build do dist/
npm run lint       # oxlint
npm run preview    # náhled produkčního buildu
```

### Struktura

| Cesta | Obsah |
|---|---|
| `src/types.ts` | Typy odpovědí REST API (odraz backendu v `backend/`) |
| `src/api.ts` | Jediný HTTP klient — autorizace, obnova tokenu, české chyby |
| `src/auth.tsx` | `AuthProvider` / `useAuth` — relace a přihlášení |
| `src/alerts.tsx` | `AlertsProvider` / `useAlerts` — zlevnění a nepřečtené chaty |
| `src/components/` | UI: karty, formulářová pole, mapa, chat, widgety |
| `src/pages/` | Stránky odpovídající cestám v `src/App.tsx` |

### Konvence

- Cesty jsou české (`/inzerat/:id`, `/obchody`, `/admin/dac7`), backend vrací anglické klíče.
- Chyby API přicházejí jako `{code, messageCs}` — na obrazovku jde `messageCs` (`ApiError`).
- Stránkování vždy `{data, nextCursor}`, limit max 50.
- Souřadnice zůstávají uvnitř filtrů; uživatel vidí jen PSČ, místo a okruh v km.

### Android — sestavení a struktura

Nativní klient stejného REST API jako web (`../backend`). Zrcadlo všech funkcí:
katalog, hledání včetně okolí, detail, prodej s fotkami, chat, profily,
přehled obchodů, upozornění na zlevnění, účet a administrace.

### Sestavení

Vyžaduje JDK 17, Android SDK 35 a `local.properties`
s `sdk.dir`.

```bash
./gradlew :app:assembleDebug          # APK → app/build/outputs/apk/debug/
./gradlew :app:testDebugUnitTest      # unit testy (JUnit 4, bez emulátoru)
./gradlew :app:connectedDebugAndroidTest  # UI testy (Espresso, běžící emulátor)
./gradlew :app:installDebug           # instalace na připojené zařízení
```

### Struktura

| Cesta | Obsah |
|---|---|
| `api/BazarApi.kt` | Retrofit rozhraní 1:1 k REST API |
| `api/BazarClient.kt` | Singleton OkHttp/Retrofit klient, tokeny v šifrovaných `SharedPreferences` (AES256-GCM), automatická obnova access tokenu při 401 (jednou, s rotovaným refresh tokenem) |
| `util/J.kt` | Bezpečné čtení Gson JSON, české formátování cen |
| `util/Ui.kt` | Callback vracený na UI vlákno + toast při chybě |
| `util/Validate.kt` | Kontrola vstupů před odesláním (shodná s webem); vrací odkaz na hlášku ve `strings.xml`, takže nepotřebuje `Context` |
| `util/Catalog.kt` | Číselníky (kategorie, stav, řazení, souhlasy): kódy pro API v kódu, popisky ve `strings.xml` |
| `util/ImageLoader.kt` | Fotky inzerátů s paměťovou cache |
| `ui/` | Obrazovky a fragmenty |
| `res/values/strings.xml` | Všechny texty aplikace včetně hlášek a tvarů podle počtu (`<plurals>`); v kódu ani layoutech nejsou české texty natvrdo |

### Poznámky k API

- `10.0.2.2` je adresa hostitelského počítače z emulátoru — výchozí adresa serveru
  jde přepsat v *Více → Adresa serveru*. Release build povoluje jen HTTPS
  (HTTP jen pro loopback/emulátor); debug build povoluje HTTP i pro LAN vývoj.
- Chyby přicházejí jako `{code, messageCs}`; `J.errMsg` zobrazí českou hlášku.
- Stránkování je kurzorové: `{data, nextCursor}`, limit max 50.
- Token se pošle jen pokud je uložený; odhlášení ho vymaže.

## 3. REST API

Základní URL zákazníka: `http://localhost:8081`. Všechny odpovědi jsou JSON
v UTF-8, kódování českých znaků je zaručeno hlavičkou `Content-Type`.

### Konvence

#### Autentizace

Chráněné endpointy vyžadují hlavičku:

```
Authorization: Bearer <accessToken>
```

Access token platí 15 minut, refresh token 30 dní. Bez tokenu server vrací
**401**; s neplatným oprávněním **403**.

#### Stránkování

Výpisy vrací jednotný tvar a neprůhledný kurzor další strany:

```json
{ "data": [ ... ], "nextCursor": "42" }
```

`nextCursor` je `null` na poslední straně. Limit je 1–50 (výchozí 20).
Většina výpisů stránkuje podle `id` (kurzor = poslední viděné `id`); hledání
(`GET /listings/search`) kóduje do kurzoru skutečný klíč řazení poslední
položky — `newest`: `id`, `priceAsc`/`priceDesc`: `cena:id`,
`relevance`: `skóre:id` — takže další strana přesně navazuje bez přeskočení
či opakování položek. Neplatný kurzor vrací `400 INVALID_CURSOR`.

#### Chyby

```json
{ "code": "DAC7_PROFILE_REQUIRED", "messageCs": "Pro publikaci doplňte daňový profil…" }
```

`code` je strojový kód pro programátora, `messageCs` hláška pro uživatele.
Klienty zobrazují `messageCs` přímo.

| HTTP | Kód | Význam |
|---|---|---|
| 400 | `VALIDATION_ERROR` | Vstup neprošel validací |
| 400 | `INVALID_*` | Chybná hodnota (geografie, cena, role, …) |
| 401 | `UNAUTHORIZED` | Chybí přihlášení |
| 401 | `INVALID_CREDENTIALS` | Špatný e-mail nebo heslo |
| 401 | `INVALID_TOKEN` | Neplatný nebo vypršelý token |
| 403 | `NOT_PARTICIPANT` | Nejste účastníkem transakce |
| 403 | `NOT_OWNER` | Nejste vlastníkem |
| 403 | `ACCOUNT_BLOCKED` | Účet zablokoval administrátor |
| 409 | `EMAIL_EXISTS` | E-mail už existuje |
| 409 | `REVIEW_EXISTS` | Transakce už byla hodnocena |
| 409 | `DISPUTE_OPEN` | K recenzi už je otevřená námitka |
| 422 | `DAC7_PROFILE_REQUIRED` | Chybí daňový profil prodejce (nad DAC7 prahem nebo obchodník) |
| 422 | `TRADER_PROFILE_INCOMPLETE` | Obchodník nemá IČO, doklad nebo čestné prohlášení |
| 429 | `RATE_LIMITED` | Překročen limit požadavků |
| 500 | `INTERNAL_ERROR` | Neočekávaná chyba |

---

### Zdravotní stav

| Metoda | Cesta | Popis |
|---|---|---|
| GET | `/health` | `{"status":"UP","db":"UP"}` — bez autentizace |

### Autentizace — `/auth`

| Metoda | Cesta | Vstup | Popis |
|---|---|---|---|
| POST | `/auth/register` | `{email, password, displayName, sellerType}` | Vrátí `{id, token, refreshToken}` |
| POST | `/auth/login` | `{email, password}` | Vrátí `{id, token, refreshToken}` |
| POST | `/auth/refresh` | `{refreshToken}` | Vymění refresh za novou dvojici (rotace — starý token se zneplatní) |
| POST | `/auth/logout` | `{refreshToken}` | Zneplatní refresh token na serveru (`204`) |

`password` musí mít alespoň 8 znaků, `sellerType` je `private` nebo `trader`.

Webový klient dostává refresh token také jako **httpOnly cookie**
(`bazar_refresh`, Path=/auth) a obnovu provádí přes cookie — token se
neukládá do localStorage. Mobilní klient a testy používají token v těle.

Refresh tokeny jsou evidované na serveru (jen SHA-256 hash, tabulka
`refresh_tokens`) a **rotují při každé obnově**: použitý token se zneplatní.
Opakované použití už zneplatněného tokenu se považuje za krádež a zneplatní
celou rodinu tokenů (uživatel se musí znovu přihlásit). Neplatný nebo exprirující
refresh vrací `401 INVALID_TOKEN`. Access token dál platí 15 minut; blokace či
smazání účtu ho zneplatní okamžitě (viz kapitola Architektura, tabulka Bezpečnost).

### Uživatel a prodejce

| Metoda | Cesta | Popis |
|---|---|---|
| GET | `/users/{id}` | Veřejný profil (bez daňových údajů) |
| GET | `/users/{id}/badges` | Odznaky prodejce — viz níže |
| GET | `/users/{id}/rating` | `{average, count}` průměrné hodnocení |
| GET | `/users/{id}/reviews` | Viditelné recenze (kurzor, limit) |
| GET | `/users/me/seller-info` | Vlastní daňový profil pro předvyplnění formuláře (AES-GCM) |
| PATCH | `/users/me/seller-info` | Uloží daňový profil (AES-GCM) |
| POST | `/users/me/id-document` | multipart `file` — doklad obchodníka (max 5 MB) |
| GET | `/seller/me/dac7-status` | `{salesCount, totalAmountCzk, isReportable}` |
| GET | `/seller/me/verification` | Stav ověření dokladu obchodníka |
| GET | `/seller/me/location` | Město a PSČ z profilu (předvyplnění) |
| PATCH | `/seller/me/location` | `{city, postalCode}` — uloží polohu do profilu |
| GET | `/users/me/export` | Export všech osobních údajů (GDPR) |
| DELETE | `/users/me` | Soft-delete účtu |
| GET | `/consents` | `{current: {purpose: granted}}` — aktuální stav souhlasů (historie je v DB a GDPR exportu) |
| POST | `/consents` | `{purpose, granted}` — nové rozhodnutí o souhlasu (GDPR, append-only) |

#### Odznaky (`GET /users/{id}/badges`)

Část je statická (typ prodejce, existence daňového profilu), část se
odvozuje z historie obchodů:

```json
{
  "trader": true,
  "privateSeller": false,
  "hasDac7Profile": true,
  "verifiedTrader": true,
  "trustedSeller": true,
  "highlyRated": true,
  "experienced": false,
  "cleanRecord": false,
  "ratingAverage": 4.7,
  "ratingCount": 12,
  "completedSales": 8
}
```

| Odznak | Podmínka |
|---|---|
| `verifiedTrader` | Obchodník, jehož doklad potvrdil administrátor |
| `trustedSeller` | Hodnocení ≥ 4,5 z ≥ 3 hodnocení |
| `highlyRated` | Hodnocení ≥ 4,8 z ≥ 5 hodnocení |
| `experienced` | 10 a více dokončených prodejů |
| `cleanRecord` | Žádná recenze odstraněná moderací (úspěšná námitka prodejce odznak neubírá — recenze se do hodnocení stejně nepočítá) |

### Inzeráty — `/listings`

| Metoda | Cesta | Popis |
|---|---|---|
| POST | `/listings` | Vložení (private bez profilu do prahu 30 inzerátů / 50 000 Kč ročně, nad prahem a vždy pro obchodníka vyžaduje daňový profil) |
| GET | `/listings/{id}` | Detail inzerátu |
| PUT | `/listings/{id}` | Úprava vlastního inzerátu |
| DELETE | `/listings/{id}` | Soft-delete |
| POST | `/listings/{id}/images` | multipart `file` — JPEG/PNG/WebP, max 5 MB a 10 fotek na inzerát; server obsah ověří podle hlavičky (rozměry vstupu max 8000 px / 40 Mpx) a full fotku normalizuje na JPEG max 2048 px bez metadat — „čistý" JPEG (bez EXIF/XMP/IPTC) v limitu se však ukládá bez překódování |
| DELETE | `/listings/{id}/images/{imgId}` | Smazání fotografie |
| GET | `/listings/{id}/images/{imgId}` | Binární data fotografie |
| GET | `/listings/{id}/rights-info` | Spotřebitelská práva k inzerátu |
| GET | `/listings/feed` | Katalog s kurzorem |
| GET | `/listings/mine` | Vlastní inzeráty přihlášeného vč. prodaných (kurzor) — vyžaduje přihlášení |
| GET | `/listings/search` | Hledání — viz níže |
| GET | `/listings/suggest` | Odhad kategorie a medianu ceny podle názvu |

Vstup: `{title, description, priceCzk, category, condition, city, lat?, lon?}`.
`priceCzk` je cena v Kč s až dvěma desetinnými místy (haléře), rozsah
`0.01`–`100000000.00`; více než 2 desetinná místa se odmítnou (400).
Souřadnice jsou volitelné a musí být zadány **obě** dohromady (jinak 400) —
publikují se jen když je prodejce výslovně pošle.

#### `GET /listings/search`

| Parametr | Význam |
|---|---|
| `q` | Dotaz, max 200 znaků; hledá celá slova (BM25) i části slov |
| `category` | Přesná hodnota kategorie |
| `minPrice`, `maxPrice` | Rozsah ceny v Kč (desetinné číslo, např. `1500.50`) |
| `lat`, `lon`, `radiusKm` | Poloha a okruh (0–2000 km), musí být všechny tři |
| `sort` | `relevance` (výchozí), `newest`, `priceAsc`, `priceDesc` |
| `cursor`, `limit` | Stránkování (limit max 50) |

### Oblíbené — `/favorites`

| Metoda | Cesta | Popis |
|---|---|---|
| GET | `/favorites/ids` | `{ids: [...]}` pro synchronizaci klienta |
| GET | `/favorites/mine` | Uložené inzeráty včetně zlevnění od uložení |
| POST | `/favorites/{listingId}` | Uložení (zapíše cenu do `price_at_save`) |
| DELETE | `/favorites/{listingId}` | Odebrání |

Odpověď `/favorites/mine` navíc obsahuje `savedPriceCzk` a `priceDrop` pro
inzeráty, jejichž cena od uložení klesla.

### Upozornění — `/notifications`

| Metoda | Cesta | Popis |
|---|---|---|
| GET | `/notifications` | Upozornění v profilu (kurzor, limit) |
| GET | `/notifications/unread-count` | `{unread: 2}` pro odznak v hlavičce |
| POST | `/notifications/{id}/read` | Označí jedno jako přečtené |
| POST | `/notifications/read-all` | Označí vše |

```json
{
  "id": 12,
  "type": "price_drop",
  "listingId": 25,
  "title": "Zlevnění: Vintage kočárek",
  "oldPriceCzk": 5000.00,
  "newPriceCzk": 3000.00,
  "read": false,
  "createdAt": "2026-10-04T23:04:13Z"
}
```

Upozornění vzniká při skutečném snížení ceny; duplicitám brání unikátní index
na `(user_id, listing_id, new_price_czk)` pro nepřečtené záznamy.

### Rezervace, transakce a obchody

Rezervace je oddělená od transakce: „Koupit nyní“ založí jen `pending`
rezervaci, prodejce ji potvrdí (`confirmed`), a teprve dokončením potvrzené
rezervace vznikne dokončená transakce (`completed`). Zrušené ani čekající
rezervace se tak nepletou do historie obchodů.

| Metoda | Cesta | Popis |
|---|---|---|
| POST | `/reservations` | Rezervace `{listingId}` — **idempotentní**, vzniká `pending` |
| GET | `/reservations/mine?role=all\|buyer\|seller` | Aktivní (pending/confirmed) rezervace přihlášeného |
| POST | `/reservations/{id}/confirm` | Prodejce potvrdí pending rezervaci (zruší ostatní pending) |
| POST | `/reservations/{id}/cancel` | Účastník zruší pending/confirmed rezervaci |
| POST | `/reservations/{id}/complete` | Dokončení potvrzené rezervace → vznikne `completed` transakce |
| GET | `/transactions/mine?role=all\|buyer\|seller` | Historie obchodů (jen `completed`/`withdrawn`) |
| GET | `/transactions/overview` | Přehled obchodů včetně získaného hodnocení |
| POST | `/transactions/{id}/withdraw` | Odstoupení spotřebitele od smlouvy |
| GET | `/transactions/{id}/withdrawal-rights` | Lhůta a nárok na odstoupení |
| POST | `/transactions/{id}/review` | Hodnocení `{rating: 1–5, text}` — kupující hodnotí prodejce, prodejce kupujícího |

Stavy rezervace: `pending` → `confirmed` → `completed` | `cancelled` | `expired`.
Stavy transakce: `completed` | `withdrawn`.

Rezervace je **idempotentní** — opakovaný požadavek stejného kupce na stejný
inzerát vrátí existující aktivní rezervaci s `created: false` (nová rezervace
má `created: true`). Klienti pošlou úvodní zprávu o rezervaci jen při skutečném
vzniku; tlačítko „Rezervováno pro vás · otevřít chat“ už jen otevře konverzaci.
Pending rezervací může být na inzerát víc (každý kupec nejvýš jednu); teprve
potvrzená rezervace ostatní blokuje (`409 LISTING_RESERVED`). Souběžné
požadavky serializuje řádkový zámek inzerátu. Prodejce může rezervaci z chatu
přiřadit vybranému kupci (`POST /chat/conversations/{id}/reserve`) nebo
přijetím jeho cenové nabídky; případná aktivní rezervace jiného kupce se zruší.
Inzerát zůstává `active` a v nabídce, jen nese příznak `reserved` /
`reservedForMe` (odvozený z potvrzené rezervace). Inzerát s potvrzenou
rezervací nelze smazat; pending rezervace smazáním zanikají. Fotografie a nové
konverzace v chatu jdou jen k aktivnímu inzerátu. Po odstoupení od smlouvy se
inzerát vrací do nabídky (`active`), pokud kvůli němu neběží jiný dokončený
obchod.

Pending rezervace vyprší po 48 hodinách, potvrzená po 7 dnech (konfigurovatelné
`app.reservations.pending-ttl` / `confirmed-ttl`, úklid každých 10 minut).
Přechody hlídá i částečný unikátní index: nejvýš jedna aktivní rezervace na
dvojici inzerát–kupec a nejvýš jedna potvrzená rezervace na inzerát.

#### `GET /transactions/overview`

```json
{
  "asSeller": { "reserved": 1, "completed": 12, "withdrawn": 0,
                "revenueCzk": 48000, "ratingAverage": 4.7, "ratingCount": 9 },
  "asBuyer":  { "reserved": 0, "completed": 3, "withdrawn": 1,
                "ratingAverage": 4.8, "ratingCount": 3 }
}
```

`reserved` počítá aktivní rezervace (pending i confirmed) dané role.

#### Odstoupení od smlouvy (§ 1829 OZ)

`POST /transactions/{id}/withdraw` — smí pouze kupující, pouze u obchodníka
(snapshot typu v transakci) a pouze do 14 dní od dokončení. Vstup volitelný
`{reason}`. Jinak `WITHDRAWAL_NOT_APPLIES` nebo `WITHDRAWAL_EXPIRED`.

`GET /transactions/{id}/withdrawal-rights` vrátí `{applies, days, completedAt,
deadline, eligible, explanationCs}` — UI podle toho zobrazí tlačítko i datum
konečného termínu.

### Hodnocení a námitky

| Metoda | Cesta | Popis |
|---|---|---|
| POST | `/reviews/{id}/response` | Veřejná odpověď prodejce (jednou) |
| POST | `/reviews/{id}/dispute` | Námitka prodejce proti hodnocení |
| GET | `/reviews/disputes/mine` | Námitky podané přihlášeným |

Hodnocení je **oboustranné** po dokončené transakci: kupující hodnotí prodejce
(`revieweeRole=seller`), prodejce kupujícího (`revieweeRole=buyer`). Každý
účastník může danou transakci ohodnotit nejvýše jednou. Recenze má příznak
`isVerifiedPurchase`. `GET /users/{id}/rating` vrací průměr zvlášť pro roli
prodejce (`sellerAverage`/`sellerCount`) i kupujícího
(`buyerAverage`/`buyerCount`); `GET /users/{id}/reviews?role=seller|buyer`
filtruje recenze podle hodnocené role (výchozí `seller`).

Námitku smí podat **jen hodnocený uživatel**, nejvýše jednu otevřenou na
recenzi (DB index). U veřejných recenzí se vrací `disputeStatus`
(`null` / `open` / `upheld` / `rejected`).

### Chat — `/chat`

| Metoda | Cesta | Popis |
|---|---|---|
| POST | `/chat/conversations` | Konverzace k inzerátu (deduplikace) |
| GET | `/chat/conversations` | Konverzace přihlášeného |
| GET | `/chat/conversations/summary` | Souhrn konverzací s poslední zprávou, protistranou a názvem inzerátu |
| GET | `/chat/conversations/{id}` | Detail konverzace: protistrana, aktuální cena inzerátu, aktivní rezervace a poslední obchod |
| POST | `/chat/messages` | `{conversationId, bodyText?, offerPriceCzk?}` — max 8 KB; s cenou vzniká strukturovaná nabídka |
| GET | `/chat/conversations/{id}/messages` | Zprávy (nejnovější první), včetně `kind` (`user`/`offer`/`system`) a stavu nabídky |
| POST | `/chat/conversations/{id}/offers/{messageId}/accept` | Prodejce přijme nabídku: změní cenu inzerátu na nabízenou a rezervuje ho kupci |
| POST | `/chat/conversations/{id}/offers/{messageId}/reject` | Prodejce zamítne nabídku bez změny ceny a rezervace (funguje i u neaktivního inzerátu) |
| POST | `/chat/conversations/{id}/reserve` | Prodejce přiřadí rezervaci kupci z této konverzace (bez změny ceny) |
| GET | `/chat/interest?listingId=` | Počet zájemců (veřejné) |

Detail konverzace obsahuje `activeReservation` (souhrn aktivní rezervace),
`transaction` (dokončený/odstoupený obchod, jinak `null`) a `reservationActions`
vypočtené serverem pro přihlášeného uživatele. Prodejce může z chatu potvrdit
pending rezervaci tohoto kupce, potvrdit prodej (u již potvrzené rezervace)
a zrušit rezervaci, kupující může zrušit svou rezervaci. Akce volají stejné
`POST /reservations/{id}/confirm`, `/complete`, `/cancel` jako sekce *Moje
obchody*; cena se bere ze snapshotu rezervace a v chatu se needituje.

Konverzace je jednoznačná pro dvojici `(buyer, seller, listing)` — UNIQUE
v databázi. Změny chatu a upozornění se webovému klientovi doručují živě přes
WebSocket `/ws` (autentizace první zprávou `{type:"auth", token}`; bez tokenu
v URL). Živé relace se každých 30 s revalidují proti revokačnímu store — po
odhlášení, změně hesla, blokaci nebo smazání účtu hub spojení zavře (klient
dostane `{"type":"auth_error","reason":...}` a reconnect už neprojde).
Polling `/chat/conversations/summary` zůstává jako fallback (a pro
Android klienta).

### Moderace a geo

| Metoda | Cesta | Popis |
|---|---|---|
| POST | `/moderation/reports` | `{targetType, targetId, reason}` |
| GET | `/geo/zip?zip=` | PSČ → souřadnice (cache v serveru) |
| GET | `/geo/reverse?lat=&lon=` | Souřadnice → místo (reverzní geokód) |

`targetType` je `listing`, `review` nebo `chat`. Důvěryhodnost hlásiče
(`trusted_flagger`) rozhoduje server — administrátor nebo uživatel
s nejméně třemi potvrzenými hlášeními; klient ji nemůže ovlivnit.

### Administrace — `/admin`

Celá skupina vyžaduje roli `ADMIN`.

#### Moderace

| Metoda | Cesta | Popis |
|---|---|---|
| GET | `/admin/moderation/queue?limit=50` | Otevřená hlášení (samotné čtení se audituje) |
| GET | `/admin/moderation/reports/{id}` | Detail hlášení včetně nahlášeného obsahu (u chatu celý přepis zpráv i skryté konverzace; audituje se) |
| POST | `/admin/moderation/{id}/approve` | Ponechat obsah |
| POST | `/admin/moderation/{id}/remove` | Odstranit (inzerát → `removed`, recenze → skrytá, chat → skrytý) |

#### Námitky na hodnocení

| Metoda | Cesta | Popis |
|---|---|---|
| GET | `/admin/disputes?limit=50` | Otevřené námitky + `openCount` |
| POST | `/admin/disputes/{id}/resolve` | `{decision: "uphold"\|"reject", note?}` |

`uphold` = námitka oprávněná → recenze se odstraní a nepočítá se do hodnocení.
`reject` = recenze zůstává v platnosti. Obě rozhodnutí jdou do auditu.

#### Ověřování obchodníků

| Metoda | Cesta | Popis |
|---|---|---|
| GET | `/admin/verifications` | Obchodníci s dokladem čekajícím na posouzení |
| POST | `/admin/verifications/{userId}/approve` | Potvrdit doklad → odznak „Ověřený obchodník“ |
| POST | `/admin/verifications/{userId}/reject` | Odmítnout (s poznámkou pro prodejce) |
| GET | `/admin/verifications/{userId}/document` | Dešifrovaný obsah dokladu pro rozhodnutí (auditováno, `no-store`) |

Rozhodnutí lze vydat jen jednou; po nahrání nového dokladu je nutné nové.

#### Uživatelé a audit

| Metoda | Cesta | Popis |
|---|---|---|
| GET | `/admin/users?q=&limit=50` | Výpis uživatelů s fulltextovým filtrem |
| POST | `/admin/users/{id}/block` | Blokace účtu (odmítne i přihlášení i refresh) |
| POST | `/admin/users/{id}/unblock` | Odblokování |
| GET | `/admin/audit?limit=50&action=` | Audit log (čtení se samo zaloguje) |

#### Daňové výkazy (DAC7)

| Metoda | Cesta | Popis |
|---|---|---|
| GET | `/admin/dac7/summary?year=` | Souhrn za rok v JSON (pro dashboard) |
| GET/POST | `/admin/dac7/export?year=&format=csv\|xml&detail=false` | Výkaz k stažení |

`detail=false` dává agregaci po prodejcích, `detail=true` jednotlivé prodeje.
Výkaz se generuje automaticky každý **5. ledna ve 3:00**; vyhotovení je v auditu.

### Správa šifrování (DEK/KEK)

Skupina vyžaduje roli `ADMIN`:

| Metoda | Cesta | Popis |
|---|---|---|
| GET | `/admin/encryption/status` | Stav envelope šifrování: KEK provider, aktivní DEK, počty DEK |
| POST | `/admin/encryption/rotate-dek` | Rotace DEK: nový aktivní DEK, starý se archivuje; staré bloby zůstávají čitelné přes `key_id`; audituje se |

Reportovatelný prodejce: **30 a více prodejů** nebo **50 000 Kč a více** obratu
v daném roce (orientační práh 2 000 €). CSV odděluje sloupce středníkem,
hodnoty s oddělovačem/uvozovkami cituje dle RFC 4180 a neutralizuje hodnoty
začínající `= + - @` (proti formula injection); XML escapuje značky a odstraňuje
neplatné řídicí znaky. Stažení výkazu i čtení souhrnu se zapisují do audit logu;
výkaz se streamuje přímo do odpovědi.

### Veřejné endpointy

Bez přihlášení lze volat:

```
GET /health, /actuator/health, /actuator/info
POST /auth/**
GET  /listings/search, /listings/feed, /listings/{id},
     /listings/{id}/rights-info, /listings/{id}/images/{imgId}
GET  /users/{id}, /users/{id}/badges, /users/{id}/rating, /users/{id}/reviews
GET  /geo/**, /chat/interest
```

### Limity požadavků

Klouzavé okno 60 s, hodnoty jdou překonfigurovat přes `app.rate-limit.*`
(v testech vypnuto přes `RATE_LIMIT_ENABLED=false`):

| Operace | Limit |
|---|---|
| Registrace (na IP) | 5 / min |
| Přihlášení (na IP) | 10 / min |
| Zprávy v chatu (uživatel) | 30 / min |
| Hlášení (uživatel) | 10 / min |
| Rezervace (uživatel) | 20 / min |
| Geokódování (IP, `/geo/**`) | 60 / min |

Limity drží omezenou paměť (prošlé klíče se zametají). Za reverzní proxy
nastavte `TRUSTED_PROXY=true`, aby se limity zakládaly na `X-Forwarded-For`
(platí jen za skutečně důvěryhodnou proxy).

## 4. Databáze

PostgreSQL v obraze ParadeDB (`paradedb/paradedb:latest` — verze obrazu není
připnutá, aktuálně běží PG 18.6, ověřeno 2026-12-11; viz [TODO.md](TODO.md))
přidává extenzi `pg_search` pro BM25 fulltext. Všechno schéma vlastní **Liquibase**; Hibernate je jen v režimu
`validate`, tedy schéma nikdy nevytváří.

### Migrace

Soubor `backend/src/main/resources/db/changelog/db.changelog-master.xml`
registruje jednotlivé změny:

| Verze | Témat |
|---|---|
| `V1__init` | Extenze (citext, cube, earthdistance, pg_search) a základ: `users`, `seller_tax_profile`, `listings`, `listing_images`, `transactions`, `reviews`, `conversations`, `messages`, `reports` |
| `V2__dac7` | `users.is_admin`, `reviews.response_text`, tabulky `consents` a `audit_log`, index dokončených prodejů |
| `V3__favorites` | Tabulka `favorites` s UNIQUE `(user_id, listing_id)` |
| `V4__favorite_price` | `favorites.price_at_save` pro rozpoznání zlevnění |
| `V5__reserve_idempotency` | Sjednocení duplicitních rezervací + UNIQUE index na jednu aktivní rezervaci |
| `V6__notifications` | Tabulka `notifications` + index, bránící duplicitám upozornění |
| `V7__review_disputes` | Tabulka `review_disputes` + UNIQUE index na jednu otevřenou námitku |
| `V8__trader_verification` | Stavy ověření dokladu obchodníka (`verification_status`, poznámka, kdo a kdy) |
| `V9__withdrawal` | Stav `withdrawn` v transakcích + čas a důvod odstoupení |
| `V10__admin_governance` | `users.blocked_at`, `users.block_reason`, indexy pro čtení auditu |
| `V11__data_encryption_keys` | Tabulka `data_encryption_keys` — zabalené DEK pro envelope šifrování |
| `V12__refresh_tokens` | Evidence rotujících refresh tokenů (jen hashe) |
| `V13__nullable_tax_profile` | Jádrová pole `seller_tax_profile` smí být dočasně prázdná (profil vzniká před vyplněním) |
| `V14__conversation_hidden` | `conversations.hidden_at` — moderátorské skrytí konverzace |
| `V15__price_decimal` | Ceny změněny z `INTEGER` na `NUMERIC(11,2)` (Kč s haléři) |
| `V16__listing_dac7_index` | Index pro roční agregaci inzerátů (DAC7) |
| `V17__image_variants` | Varianty fotek `thumb`/`medium` a rozměry |
| `V18__auth_version` | Verze oprávnění pro okamžité zneplatnění tokenů |
| `V19__chat_offers_system` | `messages.kind` (`user`/`offer`/`system`), `offer_price_czk`, `offer_status`, `offer_accepted_at` |
| `V20__buyer_reviews` | `reviews.reviewee_role` (`seller`/`buyer`), UNIQUE `(transaction_id, reviewer_id)` místo jedné recenze na transakci |
| `V21__reservation_confirmation` | `transactions.confirmed_at` (potvrzení rezervace) |
| `V22__reservations` | Samostatná tabulka `reservations`; transakce jen `completed`/`withdrawn` |
| `V23__gdpr_dac7_hardening` | `user_roles`, e-mail `email_enc` + `email_bidx`, `kyc_documents`, schéma `archive` (`dac7_sellers`, `dac7_sales`), cohort klíče, audit metadata + append-only trigger, `processing_restricted_at` |
| `V24__kyc_in_db` | `kyc_documents.content_enc` (envelope ciphertext), odstraněn `object_key`; KYC je opět v DB, ale v samostatné šifrované tabulce |

Přidání migrace: nový `V15__nazev.sql` + `changeSet` v masteru. Změny už
nasazené migrace se upravovat nesmějí — `checksum` by rozdíl odhalil.

### Tabulky

#### `users`

| Sloupec | Typ | Poznámka |
|---|---|---|
| `id` | BIGSERIAL PK | |
| `email_enc` | BYTEA | šifrovaný e-mail (envelope AES-256-GCM) |
| `email_bidx` | BYTEA | HMAC-SHA256 blind index pro přesný login/vyhledání |
| `email_bidx_key_version` | INT | verze HMAC klíče pro rotaci |
| `email` | CITEXT, nullable | legacy sloupec, po migraci vždy NULL |
| `password_hash` | TEXT | bcrypt (12 kol) |
| `display_name` | TEXT | veřejné zobrazované jméno |
| `seller_type` | TEXT | `private` \| `trader` |
| `created_at`, `deleted_at` | TIMESTAMPTZ | `deleted_at` = GDPR výmaz |
| `processing_restricted_at` | TIMESTAMPTZ | GDPR čl. 18 omezení zpracování |
| `blocked_at`, `block_reason` | TIMESTAMPTZ, TEXT | doplněno `V10` |

Role jsou v `user_roles(user_id, role)` s hodnotami `SUPPORT`, `COMPLIANCE`,
`FINANCE`, `ADMIN`; uživatel bez řádku je běžný uživatel.

#### `seller_tax_profile`

Daňové údaje prodejce. **Všechny osobní údaje jsou šifrované** (AES-GCM 256)
a uložené jako `BYTEA`:

`full_name`, `date_of_birth`, `street`, `city`, `postal_code`, `country`,
`tax_id`, `ico`, `iban`.

Nesifrované: `user_id` (PK, FK), `self_cert` (čestné prohlášení),
`verified` a `verification_status` (odkud a kdy potvrdil administrátor),
`verified_by`, `verified_at`, `verification_note`, `updated_at`.

KYC doklad je v samostatné tabulce `kyc_documents` jako `content_enc` (envelope
AES-256-GCM ciphertext); dále drží SHA-256, MIME, velikost, `key_id`, stav
(`live`/`archived`/`deleted`), `retention_until` a časy archivace/smazání.
`id_doc_bytea` v `seller_tax_profile` je legacy sloupec, po migraci vždy NULL.

Zabalené DEK drží tabulka `data_encryption_keys`
(`id`, `domain` = `seller_profile` | `dac7_archive`, `cohort`, `wrapped_dek`, `status`
`active|retired|destroyed`, `rotated_from`, `created_at`, `destroyed_at`); nejvýše jeden
aktivní DEK na doménu+cohort hlídá částečný unikátní index. Live doména má
jeden aktivní klíč; DAC7 archiv má jeden klíč na roční cohort (`2026`, …).

> Obsah šifrovaných sloupců se nikdy nevrací veřejným endpointem. Ve výkazu
> DAC7 se DIČ/IČO/IBAN dešifrují až při jeho sestavení administrátorem.

#### `listings`

`id`, `seller_id` → users, `title`, `description`, `price_czk`
(`NUMERIC(11,2)`, 0,01–100 000 000 Kč), `category`, `condition`, `city`, `lat`, `lon`, `seller_type_snapshot`,
`status` (`active` / `deleted` / `removed`), `created_at`.

`seller_type_snapshot` je neměnný: právo spotřebitele na odstoupení se řídí
typem prodejce **v okamžiku prodeje**, i kdyby prodejce později změnil profil.
Stejný snapshot se kopíruje do `transactions`.

Indexy: BM25 přes `id, title, description, category, condition, city`
(tolerantně — bez `pg_search` se přeskočí a vyhledávání padá na ILIKE),
`listings_status_idx`, `listings_seller_idx`.

#### `listing_images`

`id`, `listing_id` (ON DELETE CASCADE), `data` BYTEA, `mime`, `sort_order`,
`thumb_data`, `medium_data`, `width`, `height`.
První fotografie (`sort_order = 0`) je hlavní. Při nahrání server obsah
dekóduje (kvůli variantám) a full fotku ukládá jako JPEG s delší stranou
nejvýše 2048 px; z téhož dekódování vzniknou thumb (320 px) a medium
(1280 px). JPEG bez segmentů s metadaty (APP1/Exif, XMP, APP13/IPTC) a v
limitu rozměrů se však ukládá bez překódování — klient ho už komprimuje a
druhý ztrátový průchod by jen ublížil kvalitě. PNG/WebP a JPEG s metadaty
nebo nad limitem se vždy překódují. EXIF orientaci (JPEG APP1, PNG `eXIf`,
WebP EXIF — čte ji `metadata-extractor`) aplikuje server u všech formátů.
Nové řádky mají proto vždy `mime = image/jpeg`. Neplatný obsah, rozměry
vstupu nad 8000 px / 40 Mpx či více než 10 fotek se odmítnou.
Starší řádky před migrací V17 mohou obsahovat původní PNG/WebP; plná fotka se
tehdy vrací bez změny, chybějící varianty se doplní lazy při prvním požadavku.

#### `reservations`

`id`, `listing_id`, `buyer_id`, `seller_id`, `price_czk` (`NUMERIC(11,2)`,
snapshot), `status`, `seller_type_snapshot`, `created_at`, `confirmed_at`,
`expires_at`, `closed_at`.

```sql
CHECK (status IN ('pending', 'confirmed', 'cancelled', 'expired', 'completed'))
```

Částečné unikátní indexy: `reservations_one_active_per_buyer_listing`
(na `(listing_id, buyer_id)` pro `pending`/`confirmed`) a
`reservations_one_confirmed_per_listing` (na `listing_id` pro `confirmed`).

#### `transactions`

`id`, `listing_id`, `buyer_id`, `seller_id`, `price_czk` (`NUMERIC(11,2)`, snapshot),
`status`, `seller_type_snapshot`, `completed_at`, `withdrawn_at`,
`withdrawal_reason`.

```sql
CHECK (status IN ('completed', 'withdrawn'))
```

Index: `transactions_seller_completed_idx` (částečný, na dokončené prodeje
podle prodejce a data). Transakce vzniká až dokončením potvrzené rezervace.

`completed_at` je zásadní pro DAC7: určuje rok pro daňový výkaz. Stav
`withdrawn` je odlišný, takže odstoupené obchody do výkazu nespadají.

#### `reviews`

`id`, `transaction_id` (UNIQUE), `reviewer_id`, `reviewee_id`, `listing_id`,
`rating` (1–5), `text`, `is_verified_purchase`, `moderation_status`
(`visible` / `removed`), `response_text`, `created_at`.

#### `review_disputes`

`id`, `review_id` (CASCADE), `disputer_id`, `reason`, `status`
(`open` / `upheld` / `rejected`), `resolution_note`, `resolved_by`,
`created_at`, `resolved_at`.

`UNIQUE (review_id) WHERE status = 'open'` — dokud admin nerozhodne, nelze podat
další. Námitka vede vždy hodnoceného prodejce, takže počet potvrzených námek
propočítáme přímo po `disputer_id`.

#### `conversations` a `messages`

`conversations`: `id`, `listing_id`, `buyer_id`, `seller_id`, `created_at`,
`UNIQUE (buyer_id, seller_id, listing_id)`.
`messages`: `id`, `conversation_id` (CASCADE), `sender_id`, `body_text`
(max 8 KB), `sent_at`, index `(conversation_id, id)`.

Text zpráv se ukládá v plaintextu, aby šel moderovat; přenos je chráněn TLS.

#### `favorites`

`id`, `user_id` (CASCADE), `listing_id` (CASCADE), `created_at`,
`price_at_save` (`NUMERIC(11,2)`), `UNIQUE (user_id, listing_id)`.

#### `notifications`

`id`, `user_id` (CASCADE), `type` (`price_drop`), `listing_id` (CASCADE),
`title`, `old_price_czk`, `new_price_czk` (`NUMERIC(11,2)`), `created_at`, `read_at`.

```sql
CREATE UNIQUE INDEX notifications_price_drop_uq
  ON notifications (user_id, listing_id, new_price_czk)
  WHERE type = 'price_drop' AND read_at IS NULL;
```

Díky tomu se stejné zlevnění nevykreslí dvakrát, dokud ho uživatel
nepřečte.

#### `reports`, `consents`, `audit_log`

- `reports`: `target_type` (`listing`/`review`/`chat`), `target_id`,
  `reporter_id`, `reason`, `trusted_flagger`, `status`, `created_at`.
  Index `(status, trusted_flagger DESC, id)` — fronta řadí důvěryhodné hlásiče
  nahoru.
- `consents`: `user_id`, `purpose`, `granted`, `created_at`.
- `audit_log`: `actor_id`, `action`, `target_type`, `target_id`, `created_at`.
  Indexy podle akce a data pro čtení v administraci.

### Přehled vazeb

```
users ──1:1── seller_tax_profile
  │
  ├──1:N── listings ──1:N── listing_images
  │            │
  │            └──1:N── transactions ──1:1── reviews ──1:N── review_disputes
  │                                      │
  ├──1:N── favorites ─────────────────────┘
  ├──1:N── notifications
  ├──1:N── consents
  ├──1:N── audit_log (actor)
  ├──1:N── reports (reporter)
  └──1:N── conversations (buyer | seller) ──1:N── messages
```

Vztahy jsou cizí klíče bez ORM anotací (`@OneToMany` se nepoužívá) —
integritu hlídá databáze a JPA entity se načítají jednotlivě.

### Retence a mazání

- **Soft-delete uživatelů**: `deleted_at`; přihlášení i obnova tokenu odmítnou
  (chyba `ACCOUNT_DELETED`).
- **Daňový profil zůstává** — zákonná retence pro plnění ohlašovací povinnosti
  (DAC7). Export uživatele daňové údaje **neobsahuje**.
- **Inzeráty**: soft-delete (`status = 'deleted'`), transakce zůstávají —
  dokládají uskutečněný prodej.
- **Odstranění moderací**: `status = 'removed'`; obsah se nezobrazuje, ale
  záznam zůstává kvůli auditu.
- **Kaskády**: fotografie, oblíbené, upozornění a konverzace se mažou s
  nadřazeným záznamem.

## 5. Testování

Cílem je pokrýt pravidla, která rozhodují o bezpečnosti obchodu: oprávnění,
vlastnictví, stavy transakcí a legislativní hranice. Každý balíček má testy
odvozené z obchodního pravidla, ne ze struktur kódu.

### Backend

```bash
./backend/mvnw.sh test      # 225 unit testů (rychlé, bez kontejnerů)
./backend/mvnw.sh verify    #  + 98 integračních testů (Testcontainers)
```

Skript `backend/mvnw.sh` spouští Maven v kontejneru (lokálně nemusí být
nainstalovaný). `verify` navíc vyžaduje běžící Docker — Testcontainers v něm
zvedne PostgreSQL.

| Cíl | Testy |
|---|---|
| `test` | `**/*Test.java` — unit testy (JUnit 5, Mockito, AssertJ) |
| `verify` | navíc `**/*IT.java` — integrační testy přes HTTP |

#### Unit testy (225)

| Třída | Co ověřuje |
|---|---|
| `AesGcmServiceTest` | AES-GCM primitivy: roundtrip textu i binárních dat, odmítnutí pozměněných dat a chybného klíče |
| `EnvelopeCryptoServiceTest` | Envelope šifrování přes DEK: roundtrip, `key_id` v hlavičce blobu, selhání neznámého `key_id` |
| `KeyRegistryServiceTest` | Bootstrap prvního DEK, rotace a archivace, TTL cache aktivního DEK |
| `LocalFileKekProviderTest` | Lokální KEK ze souboru (dev/test fallback) |
| `VaultTransitKekProviderTest` | Wrap/unwrap DEK přes Vault Transit, DEGRADED režim při nedostupnosti Vaultu |
| `NotificationServiceTest` | Upozornění vzniká jen při poklesu, ne pro prodejce, duplikáty se přeskakují (i při závodu), stránkování, cizí upozornění 404 |
| `DisputeServiceTest` | Námitku podá jen hodnocený, jedna otevřená (i při závodu), `uphold` odstraní recenzi, `reject` ji nechá |
| `TransactionServiceTest` | Odstoupení: jen kupující, jen obchodník, do 14 dnů; stavy `reserved→completed/cancelled`; idempotence rezervace; jedna rezervace na inzerát; přehled obchodů; filtrování podle role |
| `UserServiceTest` | Prahové podmínky odznaků (3 a 5 hodnocení, 10 prodejů); moderací odstraněná recenze stojí čistý záznam, vyhraný spor ne |
| `Dac7ServiceTest` | Práh reportovatelnosti (30 prodejů / 50 000 Kč), agregace, oddělení CSV a XML, citování/formula-injection, kontrolní znaky XML, nezalomený výkaz při nečitelném profilu |
| `SellerServiceTest` | Ověření dokladu: schválení, zamítnutí, podmínky (neobchodník, bez dokladu, druhé rozhodnutí), nahrání vrátí „čeká“, magická hlavička dokladu, placeholder profil nepublikatelný, IBAN/DOB validace |
| `AuthServiceTest` | Registrace vždy vytvoří běžného uživatele, role administrátora jen z DB flagu, login bez enumerace účtů |
| `RefreshTokenServiceTest` | Rotace refresh tokenu, reuse zabije rodinu, odpadkový/access token 401 |
| `JwtServiceTest` | Slabý a výchozí JWT sekret odmítnut při startu |
| `JwtFilterTest` + `CurrentUserServiceTest` | Blokovaný/smazaný účet a odebraný admin neprojdou s platným tokenem |
| `SecurityConfigTest` | CORS: explicitní originy, credentials jen pro refresh cookie |
| `KekConfigTest` | DEGRADED lokální KEK zakázaný v produkčním profilu |
| `GeoServiceTest` | Parsování a cache geokódování proti mock Nominatim, chyby 4xx/5xx |
| `GlobalExceptionHandlerTest` | Klientské chyby jako 400 VALIDATION_ERROR / FILE_TOO_LARGE |
| `ApiRateLimiterTest` + `LoginRateLimiterTest` | Limity, expirace okna, zametání klíčů proti růstu paměti |
| `ListingServiceTest` | Fotky: magické hlavičky, limit 10, rozměry z hlavičky, kanonický JPEG, čistý JPEG bez překódování, EXIF orientace (JPEG i PNG `eXIf`) a cap full velikosti |
| `IntegrityRaceTest` | Závody unikátních indexů: favorita/recenze/konverzace bez generických 409 |

#### Integrační testy (97)

Všechny běží proti skutečnému PostgreSQL v kontejneru (obraz ParadeDB, aby
byly dostupné i `pg_search` a `earthdistance`) a celou aplikaci přes HTTP —
tedy se projeví i chyby v serializaci, validaci a filtraci přístupu.

| Třída | Pokryté scénáře |
|---|---|
| `CoreApiIT` | Registrace (hash hesla, konflikt e-mailu), přihlášení, obnova tokenu, vlastnictví inzerátu, geo validace, fulltextové hledání vč. stránkování podle klíče řazení, filtrování, chat + souhrn, moderace vč. chat takedownu, GDPR export a anonymizační smazání, DTO meze, JSON chybové odpovědi |
| `AuthTokenIT` | Rotace refresh tokenu přes HTTP, reuse zabije rodinu, logout odvolá, httpOnly cookie (nastavení, refresh jen přes cookie, logout maže) |
| `PriceDropNotificationIT` | Snížení ceny vyvolá upozornění, ne pro prodejce, deduplikace, označení jako přečtené, izolace cizích upozornění, badge zlevnění |
| `ReviewDisputeIT` | Námitka → fronta → rozhodnutí, skrytí recenze, zákaz druhé námitky, oprávnění, dopad na odznaky |
| `TraderVerificationIT` | Fronta dokladů, schválení a zamítnutí s poznámen, nemožnost rozhodnout dvakrát, nahrání dokladu vrátí „čeká“, zákaz ověřit neobchodníka, zákaz pro běžného uživatele |
| `TransactionLifecycleIT` | Rezervace → dokončení → hodnocení, idempotence, jen kupující hodnotí, odstoupení práv a lhůt, přehled obchodů, filtrování rolí, spotřebitelská práva u inzerátu |
| `MarketplaceFeaturesIT` | Přijetí nabídky změní cenu a rezervuje kupci (inzerát zůstává aktivní), zamítnutí nabídky bez změny ceny (i u neaktivního inzerátu), přiřazení/zrušení rezervace vybranému kupci, oboustranné hodnocení a oddělené průměry, detail nahlášeného chatu pro administrátora |
| `AdminGovernanceIT` | Audit log (včetně záznamu o vlastním čtení), filtrování podle akce, výpis uživatelů, blokace znemožní přihlášení, ochrana administrátora a sebe sama, souhrn a export DAC7 |

Všechny IT třídy sdílejí jednu PostgreSQL pro celý JVM (kontejner se zvedá
jednou, Spring kontext se cachuje). Testy, které potřebují vlastní výsledky,
proto používají unikátní e-maily, názvy a filtry (`?category=Geo test 9911`),
aby výsledky nezkalila data sousedních tříd.

#### Pokrytí kódu

JaCoCo (report v `backend/target/site/jacoco/index.html` po `verify`, stav k 2026-12-11):

```
Řádky: 1204 / 1713 = 70,3 %  (instrukce: 80 %)
```

| Package | Pokrytí instrukcí |
|---|---|
| `config` (bezpečnost, CORS) | 98 % |
| `domain` (entity, accessory) | 100 % |
| `crypto` + `crypto.envelope` (AES-GCM, DEK/KEK) | 81 % / 82 % |
| `exception` | 82 % |
| `controller` | 77 % |
| `dto` | 88 % |
| `service` (obchodní logika) | 80 % |
| `security` (JWT, rate limit) | 89 % |
| `scheduler` (roční cron) | 5 % |

Nepokryté jsou hlavně triviální accessory, cron a odvozené převody
entit — testy cíleně na pravidla, ne na každý setter.

### Frontend

Kontrola typů je součástí buildu, takže chyba v kontraktu s API build zastaví:

```bash
cd frontend
npm test            # Vitest (unit + komponentové testy přes jsdom)
npm run typecheck   # tsc, bez emitování
npm run build       # typecheck + produkční build
npm run lint        # oxlint
```

`tsconfig` používá `strict`, `noUnusedLocals`, `noUnusedParameters`
a `verbatimModuleSyntax`. Typy odpovědí API jsou v `src/types.ts` jako odraz
serveru, takže změna kontraktu na backendu se projeví chybou překladu.

### Android

```bash
cd android
./gradlew :app:testDebugUnitTest          # 127 unit testů (JVM, bez emulátoru)
./gradlew :app:connectedDebugAndroidTest  # 21 UI a instrumentačních testů (běžící emulátor nebo telefon)
./gradlew :app:assembleDebug              # release: ./gradlew :app:assembleRelease (minifikace; podpis přes KEYSTORE_* env)
```

Vyžaduje JDK 17 a Android SDK 35.

#### Unit testy (127)

Běží na JVM — nepotřebují emulátor.

| Třída | Co ověřuje |
|---|---|
| `JTest` | Odolné čtení JSON: chybějící klíč, `null`, nestavový objekt → nikdy výjimka; české formátování ceny |
| `ErrorMessageTest` | Česká chybová hláška ze serveru (`messageCs`) pro toast; jinak záložní text s HTTP stavem, i u HTML nebo prázdné odpovědi |
| `ValidateTest` | Stejná pravidla jako backend: e-mail, heslo, jméno a příjmení, délky názvu a popisu, cena (nejvýš 2 desetinná místa, 0,01 Kč – 100 000 000 Kč), PSČ, datum narození, IBAN včetně kontrolního součtu mod-97; hláška nese i název pole |
| `CzkTest` | Zápis ceny s čárkou, tečkou i mezerami v tisících, nejvýš 2 desetinná místa, limity backendu, zobrazení celých částek bez haléřů |
| `CatalogTest` | Kódy kategorií, stavů, řazení a souhlasů přesně sedí s webem a backendem; každá volba má vlastní popisek |
| `DatesTest` | Datum a čas z API česky (`5. 3. 2026 9:07`), chybějící a nečitelné datum |
| `ChatTimeTest` | Čas zprávy v chatu: dnes jen čas, letos den a čas, starší celé datum; převod z UTC do místního času |
| `SellerInfoCacheTest` | Hvězdičky prodejce: zaokrouhlení průměru, vždy 5 znaků |
| `ListingDraftTest` | Koncept inzerátu se ukládá, jen když je něco vyplněné |
| `FilesTest` | Typ fotky nebo dokladu podle obsahu (PNG, JPEG, GIF, WebP, PDF), neznámý obsah → `null` |
| `ImageCompressorTest` | Komprese fotek: kdy poslat originál, zmenšení delší strany (nikdy nezvětší), dohodnuté limity |
| `ImageVariantTest` | Velikosti fotek: URL s `?variant=thumb/medium` (full bez parametru) a rozpoznání velikosti z URL pro limit dekódování |
| `AlertsTest` | Počítání nepřečtených konverzací (cizí poslední zpráva novější než naposledy viděná) a součet pro odznak |
| `BazarApiTest` | Kontrakt s API přes MockWebServer: cesty, metody a těla požadavků (inzeráty, chat, počet zájemců, upozornění, geokód, nahrání a smazání fotky), validace všech metod Retrofitem, chybové stavy 422 a 403 |
| `BazarClientTest` | Obnova access tokenu při 401 (single-flight, rotace, čištění relace při zamítnutí) |
| `TokenStoreTest` | Role admina z uloženého tokenu (i po obnově a odhlášení), uložení jen platné adresy serveru |
| `JwtClaimTest` | Čtení claimu `admin` z JWT; poškozený token nikdy neznamená admina |
| `ServerUrlTest` | Validace adresy serveru (HTTPS v release, HTTP jen debug/loopback) |

#### UI a instrumentační testy (21)

Běží na emulátoru nebo telefonu (Espresso, `src/androidTest/`). Nepotřebují
běžící backend — kontrolují jen to, co aplikace udělá sama před odesláním
na server. Každý test se nejdřív odhlásí, takže v emulátoru odhlásí i vás.
Animace se při testech vypínají (`animationsDisabled` v `build.gradle.kts`).

| Třída | Co ověřuje |
|---|---|
| `AuthActivityTest` | Přihlášení: chybný e-mail a krátké heslo ukážou hlášku; přepnutí na registraci zobrazí jméno a příjmení; registrace bez jména; po otočení telefonu zůstane režim i vyplněný e-mail |
| `MainNavigationTest` | Host: start na *Domů*, spodní navigace, ve *Více* není Můj účet ani Administrace, *Prodat* vyžaduje přihlášení, tlačítka Přihlásit/Registrovat, neplatné PSČ, prázdné Oblíbené a návrat na *Domů* |
| `LocalStoresTest` | Úložiště v telefonu: naposledy zobrazené (pořadí, bez duplicit, max 8), oblíbené hosta, koncept inzerátu zvlášť pro každého uživatele |

### Co záměrně netestujeme

- **E2E testy proti běžícímu serveru.** Obrazovky, které potřebují data ze
  serveru (detail, chat, obchody, administrace), se v UI testech neověřují —
  byly by křehké a závislé na stavu databáze. Totéž chování kryjí integrační
  testy backendu přes HTTP a testy kontraktu v klientech.
- **Načítání obrázků** (`ImageLoader`) — ověřuje se jen výpočet variant
  a komprese, ne samotné stahování.
- **Vizuální layout.** Ručně na emulátoru a v prohlížeči.
- **Cron pro DAC7** — spouští se ročně; jeho logika je pokryta testy
  `Dac7ServiceTest`, takže se testuje logika, ne plánovač.

### Jak přidat test

1. **Backend unit** — třída `*Test` v `src/test/java/cz/bazar/service/`, mocky
   repository, metoda `ok(...)`/`ne(...)` podle názvu testu.
2. **Backend integrační** — třída `*IT` v `src/test/java/cz/bazar/it/` dědí z
   `AbstractIntegrationTest`, volá API přes `get/post/...` helpery.
3. **Android unit** — `src/test/java/cz/bazar/android/util/` nebo `api/`
   (čistá logika bez `Context`).
4. **Android UI** — `src/androidTest/java/cz/bazar/android/ui/`, obrazovka se
   spustí přes `ActivityScenario.launch(...)` a ovládá Espressem
   (`onView(withId(...)).perform(click())`).

## 6. Uživatelská příručka

Příručka pro všechny, kdo PosliToDal používají — od hosta, který jen
prohlíží, po administrátora. Nepředpokládá žádné technické znalosti.

Obsah:
1. [Začínáme](#1-začínáme)
2. [Prohlížení a hledání](#2-prohlížení-a-hledání)
3. [Registrace a účet](#3-registrace-a-účet)
4. [Prodej](#4-prodej)
5. [Chat a rezervace](#5-chat-a-rezervace)
6. [Nabídka vlastní ceny](#6-nabídka-vlastní-ceny)
7. [Oblíbené a upozornění](#7-oblíbené-a-upozornění)
8. [Hodnocení a námitky](#8-hodnocení-a-námitky)
9. [Ochrana spotřebitele](#9-ochrana-spotřebitele)
10. [Moje obchody](#10-moje-obchody)
11. [Prodej jako obchodník](#11-prodej-jako-obchodník)
12. [Administrace](#12-administrace)
13. [Soukromí a bezpečnost](#13-soukromí-a-bezpečnost)
14. [Časté dotazy](#14-časté-dotazy)
15. [Mobilní aplikace (Android)](#15-mobilní-aplikace-android)

---

### 1. Začínáme

**PosliToDal** je bazar použitého zboží: lidé tu prodávají věci, které už
nepotřebují, a nakupují od sebe. Ke všemu můžete přistupovat bez účtu —
jen nakupovat, prodávat a psát si zprávy musíte po přihlášení.

| Kde | Adresa |
|---|---|
| Web | `http://localhost:3000` |
| Android | aplikace *PosliToDal* |

Přihlášení je v pravém horním rohu (na mobilu **Více → Přihlásit**).
Účet zakládá registrací — trvá to půl minuty. Ovládání mobilní aplikace
popisuje samostatná [kapitola 15](#15-mobilní-aplikace-android).

---

### 2. Prohlížení a hledání

#### Katalog

Na úvodní stránce vidíte nejnovější inzeráty. Scrollováním dolů načítáte další.
Nad katalogem je řádek **Naposledy zobrazené** — rychlý návrat k tomu, co
jste právě prohlíželi (uloženo jen v tomto prohlížeči).

#### Hledání

Na úvodní stránce vyplňte vyhledávací pole a případně filtr kategorie, ceny,
okolí a řazení, pak klikněte na **Hledat**. Můžete
kombinovat:

- **Slovo nebo jeho část** — napište `kůň` a najdete i „Vintage koňárna“.
- **Kategorie** — Elektronika, Sport, Nábytek, Móda, Auto-moto, Dům a zahrada,
  Ostatní.
- **Cena** — od a do v Kč.
- **Okruh kolem místa** — zadejte PSČ (např. `110 00`), stiskněte **Použít okolí**
  a doplňte poloměr v kilometrech. PSČ se automaticky předvyplní z vašeho
  profilu.
- **Řazení** — Relevance, Nejnovější, Nejlevnější, Nejdražší.

Tip: pokud vám z profilu předvyplní PSČ, stačí doplnit okruh a hledat.

#### Detail inzerátu

Kliknutím na kartu se dostanete na detail, kde najdete:

- **velkou fotografii** a náhledy dalších (kliknutím otevřete zvětšenou verzi;
  v ní fungují klávesy ← → a `Esc`),
- **mapu polohy** — pokud prodejce souhlasil se zveřejněním přesného místa,
  jinak uvidíte jen město (to je běžné a kvůli soukromí),
- **prodejce** s jeho hodnocením a odznaky — kliknutím otevřete jeho profil,
- **informaci o spotřebitelských právech** (viz [kapitola 9](#9-ochrana-spotřebitele)),
- **hodnocení prodejce** a možnost nahlásit inzerát.

---

### 3. Registrace a účet

#### Registrace

1. Klikněte **Registrace**.
2. Vyplňte e-mail, heslo (minimálně 8 znaků), jméno a příjmení.
3. Zvolte, jestli jste **soukromník** nebo **obchodník** (prodej zboží
   z povinného výběru v podnikání). Obchodník navíc vyplní IČO, nahraje doklad
   a čestné prohlášení — viz [kapitola 11](#11-prodej-jako-obchodník).
4. Potvrďte registraci.

Heslo se nikam neukládá v čitelné podobě.

#### Můj účet

Do účtu se dostanete přes avatar v pravém horním rohu → **Můj účet**. Zde
upravíte:

- **Daňový profil** — jméno, datum narození, adresa, DIČ, IČO, IBAN. Údaje jsou
  **šifrované** a vidí je jen správce bazaru, protože se jimi hlásíte finančním
  úřadům (viz [kapitola 13](#13-soukromí-a-bezpečnost)).
  *IBAN kontrolujeme formát i kontrolní součet hned, jak píšete.*
- **Stav hlášení do finančního úřadu** — uvidíte, kolik jste leto prodali,
  jaký máte obrat a zda vás to už k hlášení opravňuje.
- **Moje inzeráty** — editace a smazání.
- **Uložené inzeráty** — přechod do oblíbených.
- **Oprávnění pro web** — souhlas s cookies, analytikou či marketingem.
  Souhlas můžete kdykoli změnit.
- **Moje data** — export všech non-DAC7 osobních údajů (JSON) a smazání účtu (DAC7 data se archivují).

#### Přehled obchodů

Odkaz **📦 Moje obchody** v hlavičce (na mobilu *Více → Moje obchody*) zobrazí
souhrn: kolik prodejů jste uzavřeli, jaký máte obrat a jaké jste získali
hodnocení. Níže je seznam jednotlivých obchodů s jejich stavem.

---

### 4. Prodej

#### Než začnete

Jako soukromý prodejce můžete vložit inzerát i bez daňového profilu — profil je
povinný až ve chvíli, kdy počet vašich inzerátů vytvořených v kalendářním roce
(včetně nového) dosáhne **30**, nebo součet jejich cen (včetně nového) dosáhne
**50 000 Kč** (DAC7). Do počtu se započítávají i smazané inzeráty. Nad prahem
systém vložení odmítne a ukáže odkaz přímo do formuláře. Obchodník musí mít
daňový profil vždy.

#### Vložení inzerátu

1. Klikněte **Prodat**.
2. **Rychlé doplnění** (volitelné, sbalitelné) — *Hledat přes Google Lens*
   otevře Lens v novém okně; nahrajte tam fotku a název nebo popis
   zkopírujte zpět. Google Lens nejde vložit do iframe (posílá
   `X-Frame-Options: SAMEORIGIN`/`DENY`), proto odkaz zůstává v novém okně.
3. Vyplňte **název** a **popis**. Uveďte stav, případné vady a co k věci patří —
   upřímný popis šetří čas oběma stranám.
4. **Cena** (v Kč, až na 2 desetinná místa / haléře), **kategorie**, **stav**, **lokalita** (město).
5. **Přesná poloha** (volitelné) — zadejte PSČ, klikněte do mapy nebo použijte
   *📍 Moje poloha*. Poloha se předvyplní z profilu; pokud se liší, systém
   vám nabídne profil aktualizovat. **Bez polohy uvidí kupci jen město** —
   přesnou polohu zveřejňujte jen tehdy, když vám to vyhovuje.
6. **Fotky** — až 10, JPEG/PNG/WebP, do 5 MB. První je hlavní; pořadí měníte
   šipkami. Fotky můžete i přetáhnout nebo vložit ze schránky (`Ctrl+V`).
   Prohlížeč je předem zmenší na 2048 px a zahodí EXIF/GPS; server fotku navíc
   zkontroluje, případně překóduje a odvodí náhledy.
7. **Pokračovat na náhled** — uvidíte přesně to, co uvidí ostatní.
8. **Publikovat**.

Rozepsaný koncept se ukládá do prohlížeče, takže když se vrátíte, neztratíte
ho. Koncept smažete tlačítkem *Začít znovu*.

#### Úprava a smazání

**Můj účet → Moje inzeráty → Upravit**. Lze změnit text, cenu, kategorii, stav,
město i polohu a přidat nebo smazat fotografie. **Pokud snížíte cenu, všem,
kdo mají inzerát v oblíbených, automaticky přijde upozornění.**

Smazání je měkké — inzerát zmizí z katalogu, ale zůstává jako doklad
uskutečněného obchodu.

#### Duplikace

V detailu vlastního inzerátu je **Duplikovat inzerát** — otevře předvyplněný
formulář (fotky se neduplikují).

---

### 5. Chat a rezervace

#### Rezervace jedním kliknutím

**Koupit nyní** vloží čekající rezervaci (`pending`) a zároveň otevře chat
s předvyplněnou zprávou, že věc rezervujete. Prodejce tak hned ví, o co jde;
potvrdí ji tlačítkem *Potvrdit rezervaci* (v chatu nebo v *Moje obchody*).
Čekající rezervací může být víc, teprve potvrzená (`confirmed`) ostatní
blokuje a inzerát se v nabídce označí jako „Rezervováno“. Čekající rezervace
vyprší po 48 hodinách, potvrzená po 7 dnech.

Rezervace je **jeden klik** — když stisknete omylem dvakrát, nevzniknou dvě,
vrátí se ta samá. Prodejce může rezervaci z chatu přiřadit jinému zájemci
(tlačítko *Rezervovat tohoto kupujícího*); předchozí rezervace se zruší a
inzerát zůstává aktivní v nabídce s odznakem „Rezervováno“.

#### Komunikace

V chatu můžete použít **rychlé odpovědi** (tlačítka nad polem). Kupující vidí
*Je to ještě dostupné?*, *Šla by sleva?*, *Kdy by bylo možné předání?*,
*Pošlete prosím více fotek.*; prodejce dostane odpovídající odpovědi na běžné
dotazy kupujících (*Ano, je stále k dispozici.*, *Děkuji za zájem, domluvme se.*
atd.).

Na kartě inzerátu vidíte počet zájemců (🔥 n× má zájem).

#### Dokončení obchodu

Po předání se potvrzená rezervace dokončí v *Moje obchody* (tlačítko
*Potvrdit předání* / *Dokončit prodej*) nebo v chatu tlačítkem *Potvrdit
prodej*. Tím vznikne dokončená transakce a v chatu se objeví výrazný pruh i
systémová zpráva **Dokončeno — prodáno za částku kupujícímu jméno**. Dokončený
obchod otevírá oboustranné hodnocení a — jde-li o nákup od obchodníka — právo
odstoupení.

Když předání nevyjde, rezervaci můžete **zrušit**. Chat se aktualizuje živě
přes WebSocket (zprávy, nabídky, rezervace i oznámení o zlevnění).

---

### 6. Nabídka vlastní ceny

Pokud vám cena nevyhovuje, v detailu inzerátu vyplňte pole **Vaše nabídka
(Kč)** a stiskněte **Nabídnout cenu**. Otevře se chat s předvyplněnou
zprávou, ve které je vaše částka i název věci.

Nabídka je v chatu **strukturovaná karta s částkou**. Prodejce ji může
tlačítkem **Přijmout nabídku** přijmout — potvrzovací dialog ho upozorní, že
se **cena inzerátu změní na nabízenou částku** a inzerát bude rezervován
tomuto kupujícímu (zůstává aktivní v nabídce). Tlačítkem **Zamítnout** ji může
prodejce odmítnout s potvrzením — cena inzerátu i rezervace zůstanou beze
změny, kupující může poslat novou nabídku. Odmítnout lze i nabídku u inzerátu,
který mezitím přestal být aktivní. Kupující může nabídnout cenu i přímo v chatu.

> **Tip:** Nabídka mívá vyšší šanci než dotaz typu „Kolik byste chtěl?“.
> Konkrétní částka je pro prodejce snazší posoudit.

---

### 7. Oblíbené a upozornění

#### Uložení

Tlačítko **Přidat do oblíbených** (srdíčko) na kartě nebo v detailu.
Přihlášení uživatele je ukládá do **profilu** — uvidí je na každém zařízení.
Jako host si srdíčka držíte jen v tomto prohlížeči; po přihlášení se
automaticky přesunou do profilu.

*Uložené inzeráty → Oblíbené* (odkaz v hlavičce).

#### Upozornění na zlevnění

U každého uloženého inzerátu si systém pamatuje cenu z doby uložení:

- v **Oblíbených** uvidíte zelený odznak *−500 Kč od uložení*,
- jakmile prodejce **sníží cenu**, přijde vám **upozornění** ve zvonku
  v pravém horním rohu (na mobilu číslo na záložce **Více** a v *Více → Upozornění*),
- nepřečtená upozornění poznáte podle zvýraznění v seznamu, tlačítko
  *Přečíst vše* je označí všechna najednou.

Stejné zlevnění se neopakuje — po přečtení může přijít další.

---

### 8. Hodnocení a námitky

#### Hodnocení prodejce

Po **dokončeném obchodu** vám v detailu inzerátu (i v *Moje obchody*) nabídne
tlačítko **⭐ Ohodnotit prodejce**. Hodnocení je od **1 do 5 hvězd** plus text.

Důležité vlastnosti:

- **ověřený nákup** — hodnotit mohou jen účastníci dokončené transakce,
- **oboustranné hodnocení** — kupující hodnotí prodejce a prodejce kupujícího
  (každý nejvýše jednou za obchod); u kupujícího se hodnocení zobrazí v jeho
  profilu a prodejce ho vidí v chatu při rozhodování, komu rezervovat,
- hodnocení je **veřejné** a počítá se zvlášť do průměru prodejce a kupujícího.

#### Odpověď prodejce

Prodejce může na každé hodnocení reagovat **jednou veřejnou odpovědí**
(tlačítko *Odpovědět* u recenze). Jeho odpověď se zobrazí pod hodnocením.

#### Námitka proti hodnocení

Cítíte-li hodnocení jako nespravedlivé, můžete se **proti němu ohradit**
(tlačítko *⚖️ Ohradit se proti tomuto hodnocení* pod recenzí):

1. Napište důvod (minimálně 10 znaků) a podajte námitku.
2. **Administrátor ji posoudí.** U recenze se pak objeví *Námitka se řeší*.
3. Rozhodnutí:
    - **námitka potvrzena** → recenze se odstraní a nepočítá se do hodnocení,
    - **námitka zamítnuta** → recenze zůstává v platnosti.

Do rozhodnutí **vaše hodnocení pro ostatní kupce nemění** — to je záměr,
aby se hodnocení nedalo snadno mazat. Námitky evidujeme, abychom opakované
neférové hodnocení postihli (viz odznak *Bez stížností*).

#### Odznaky pro poctivé obchodníky

U jména prodejce se zobrazují odznaky odvozené z **reálné historie**, ne
reklamou:

| Odznak | Znamená |
|---|---|
| ✓ Ověřený obchodník | doklad totožnosti potvrdil administrátor |
| Důvěryhodný prodejce | hodnocení 4,5+ a žádná potvrzená námitka |
| Vysoké hodnocení | průměr 4,8+ z 5 a více hodnocení |
| Zkušený prodejce | 10 a více dokončených prodejů |
| Bez stížností | žádná recenze odstraněná moderací (spor prodejce ji může vrátit) |

Odznaky se objeví až po skutečném výkonu — nový účet žádné nemá.

---

### 9. Ochrana spotřebitele

#### Právo na odstoupení (14 dní)

Když kupujete **od obchodníka**, máte podle § 1829 občanského zákoníku
**14 dní na odstoupení od smlouvy** bez udání důvodu.

- U každého inzerátu obchodníka najdete **modré upozornění** s vysvětlením.
- Po dokončení obchodu se v *Moje obchody* objeví tlačítko
  **Odstoupit od smlouvy (do 18. 10.)** s konkrétním datem.
- Po stisknutí můžete uvést důvod (není povinný).

**Kdy právo odstoupení neplatí:** u nákupu od soukromné osoby — tam vám
systém vysvětlí, že se neuplatní, a nabídne vhodnější řešení (dohoda
s prodejcem). Po odstoupení se obchod označí *Odstoupeno od smlouvy* a
prodejci ani vám se do obratu pro daňové účely nezapočítá.

> Vždy si nechte dohodu písemně (zpráva v chatu) — u soukromé osoby vám
> právní ochrana 14 dní neposkytuje.

#### Spotřebitelské informace

U každého detailu inzerátu je běžně dostupné, jestli 14denní právo platí.
Prodejci typu ukládá **neměnný snímek** — změna profilu později vaše právo
neodstraní.

---

### 10. Moje obchody

*Moje obchody* (📦 v hlavičce) ukazuje souhrn, **Aktivní rezervace** a
**Historii obchodů**. Přepínač nahoře filtruje **Vše / Nákupy / Prodeje**.

V aktivních rezervacích vidíte pending i potvrzené rezervace:

| Stav rezervace | Akce |
|---|---|
| **Čeká na potvrzení prodejcem** (pending) | Prodejce: Potvrdit rezervaci; oba: Zrušit rezervaci |
| **Rezervováno – čeká na předání** (confirmed) | Dokončit prodej / Potvrdit předání; Zrušit rezervaci |

V historii obchodů jsou jen skutečně dokončené nebo odstoupené transakce:

| Stav transakce | Akce |
|---|---|
| **Dokončeno** | Ohodnotit protistranu, odstoupit od smlouvy (u obchodníka) |
| **Odstoupeno od smlouvy** | nic — právo spotřebitele bylo uplatněno |

Zrušené rezervace se do historie obchodů nepočítají. Nahoře najdete čísla:
dokončené prodeje, obrat, **získané hodnocení** a počet aktivních rezervací.

---

### 11. Prodej jako obchodník

Pokud prodáváte zboží z podnikání, zvolte při registraci **Obchodník**.
Systém vás pak podle nařízení (DSA) a zákona o obchodní registraci
podrobněji ověří — to je pro obchodníky běžné a zákonné.

#### Co musíte mít

1. **Vyplněný daňový profil** včetně **IČO** a **IBAN** (k výpočtu ceny,
   prodeji a případnému vrácení peněz).
2. **Čestné prohlášení** — potvrzení, že nejde o spotřební zboží.
3. **Kopii dokladu totožnosti** — nahrajete v účtu (obrázek nebo PDF, do 5 MB).

#### Jak to funguje

1. **Nahrajte doklad** v *Můj účet → Daňový profil → Ověření obchodníka*.
2. Doklad má stav *Čeká na posouzení administrátorem*. Prodejovat můžete
   mezitím — potvrzení není podmínkou.
3. Administrátor doklad posoudí a schválí (odznak **✓ Ověřený obchodník**)
   nebo odmítne s vysvětlením. **Stav uvidíte v účtu**, obsah dokladu
   se nikdy nezobrazuje.
4. Když doklad znovu nahrajete (např. protože se změnil), čeká na nové
   posouzení.

#### Povinnosti obchodníka

- Uvádět stav zboží a případné vady — jinak může být prodej spotřebitelsky
  nepoctivý.
- Respektovat **14denní právo na odstoupení**.
- Vést evidenci pro **daňové výkazy** (viz níže).

#### Daňové výkazy (DAC7)

Systém automaticky připravuje výkaz pro finanční úřady. Uvidíte v účtu
položku **DAC7 stav**: počet prodejů, obrat a zda vás to opravňuje k hlášení
(prah: **30 prodejů nebo 50 000 Kč ročně**). Výkaz se sestavuje každý rok
a jeho vyhotovení eviduje administrátor.

---

### 12. Administrace

Do administrace se dostanete z hlavní nabídky jen přihlášený administrátor.
Má šest sekcí:

#### Moderační fronta

Hlášení uživatelů na inzeráty, recenze a chaty. Důvěryhodné hlásiče
(administrátor a uživatelé s nejméně třemi potvrzenými hlášeními) jsou
nahoře. U každého hlášení jde **Zobrazit obsah** (u chatu celý přepis zpráv
i skryté konverzace, u inzerátu/recenze jejich obsah) a rozhodnout
**Ponechat** nebo **Odstranit** (inzerát zmizí z nabídky, recenze se skryje,
chat se skryje účastníkům).

#### Námitky na hodnocení

Otevřené námitky prodejců. U každé se rozhodne **Potvrdit námitku**
(recenze se odstraní) nebo **Zamítnout** (recenze zůstane). Volitelná poznámka
se uloží do auditu a zobrazí v rozhodnutí.

#### Ověření obchodníků

Obchodníci s nahraným dokladem, kteří čekají na posouzení. **Potvrdit doklad**
udělí odznak *Ověřený obchodník*, **Odmítnout** vrátí prodejce k nahrání
nového. Poznámka se prodejci zobrazí v účtu.

#### Uživatelé

Výpis uživatelů s vyhledáváním podle e-mailu nebo jména. **Blokovat** účet
zablokuje přihlášení (poznámka se uloží do auditu), **Odblokovat** vrátí
přístup. Administratory blokovat nelze.

#### Audit log

Záznamy důležitých akcí: rozhodnutí moderace, námitky, ověření, blokace,
generování daňových výkazů. Filtruje se podle názvu akce. **Samotné čtení
auditu se také zaznamenává.**

#### Daňové výkazy (DAC7)

Souhrn za rok (počet prodejců, prodejů, obrat) a dva exporty:

- **Souhrn prodejců** — agregace po prodejcích s DIČ, IČO a IBAN,
- **Detail prodejů** — jednotlivé prodeje s datem a částkou,

ve formátu CSV nebo XML. Výkaz se generuje automaticky každý **5. ledna**
a jeho vyhotovení je v auditu.

---

### 13. Soukromí a bezpečnost

#### Vaše údaje

- **Heslo** se neukládá čitelně — používá se bcrypt.
- **Daňové údaje** (jméno, datum narození, adresa, DIČ, IČO, IBAN) jsou
  **šifrované** (AES-GCM) a nikdo je nevidí v aplikaci. Přístup k nim má jen
  správce kvůli zákonným povinnostem.
- **Export dat** — v *Můj účet → Moje data* dostanete všechny své údaje
  jedním souborem. Daňové údaje v exportu záměrně **nejsou**.
- **Smazání účtu** — *Můj účet → Smazat účet*. Účet přestane fungovat
  okamžitě, e-mail se anonymizuje (adresa se uvolní pro novou registraci),
  aktivní inzeráty zmizí z nabídky a otevřené rezervace se zruší. Export před
  smazáním obsahuje i vaše transakce, zprávy, hodnocení, hlášení a upozornění.
  **Daňový profil zůstává archivovaný**, protože ho musíme uchovat pro daňové
  hlášení (zákonná retence).
- **Souhlasy** — cookies, analytiku a marketing řídíte sami; souhlas můžete
  kdykoli odebrat.
- **Poloha** — přesné souřadnice zveřejníte jen tehdy, když to v inzerátu
  nastavíte. Jinak se ukazuje jen město.

#### Doporučení

- používejte silné a jedinečné heslo,
- na veřejném Wi-Fi přihlašujte přes `https`,
- před odevzdáním věci domluvte předání písemně v chatu.

---

### 14. Časté dotazy

**Nemůžu vložit inzerát, píše „doplňte daňový profil“.**
Vyplňte *Můj účet → Daňový profil*. Jako soukromý prodejce potřebujete profil
ve chvíli, kdy letošní inzeráty (včetně nového) dosáhnou 30 kusů nebo 50 000 Kč;
obchodník ho potřebuje vždy.

**Obchodník: „musí mít IČO, doklad a čestné prohlášení“.**
Jste v části pro obchodníka. IČO vyplňte v daňovém profilu, doklad nahrajte
tlačítkem *Nahrát doklad*. Doklad musí být nahrát **před uložením profilu**.

**Rezervoval jsem věc, ale prodejce neodpovídá.**
V *Moje obchody* rezervaci zrušíte a můžete hledat dál.

**Zakoupil jsem něco od obchodníka a chci to vrátit.**
*Moje obchody → Odstoupit od smlouvy* (do 14 dní od dokončení). Datum
konečného termínu vidíte na tlačítku.

**Koupil jsem od soukromé osoby a věc nevyhovuje.**
14denní právo odstoupení se neuplatní. Domluvte se v chatu — u soukromé
osoby je to věc dohody. Případ poškození hlaste (viz níže).

**Hodnocení není spravedlivé.**
Prodejce může podat námitku (viz [kapitola 8](#8-hodnocení-a-námitky)). Jako
kupující můžete inzerát nahlásit přes *Nahlásit inzerát*.

**Přišel mi zvonek s odkazem na inzerát.**
Otevře se detail inzerátu, který prodejce opravdu snížil. Upozornění vám
nepřijde jen tehdy, když nejste přihlášeni nebo nemáte inzerát v oblíbených.

**Nefunguje přihlášení po 10 pokusech.**
Z bezpečnosti je tu omezení 10 přihlášení za minutu na stejnou síť. Zkuste to
za chvíli.

**Změnil jsem adresu serveru na mobilu.**
*Více → Adresa serveru*. Výchozí `http://10.0.2.2:8081` odpovídá hostiteli
z pohledu emulátoru; na skutečném telefonu zadejte adresu počítače v síti.

**Chci někoho nahlásit.**
V detailu inzerátu *Nahlásit inzerát* a napište důvod. Zpracuje ho
administrátor v moderační frontě.

---

### 15. Mobilní aplikace (Android)

Mobilní aplikace *PosliToDal* umí totéž co web — prohlížet a hledat, prodávat,
psát si v chatu, rezervovat, hodnotit i spravovat účet. Používá stejný účet
i stejná data, takže je jedno, kde začnete a kde pokračujete.

#### Instalace a první spuštění

1. Aplikaci nainstalujte z APK souboru (sestavení viz
   [Android — sestavení a struktura](#android--sestavení-a-struktura)).
2. Při prvním spuštění se aplikace připojuje na adresu
   `http://10.0.2.2:8081`, která funguje jen v **emulátoru** na počítači,
   kde běží server.
3. Na **skutečném telefonu** otevřete *Více → Adresa serveru* a zadejte
   adresu serveru — v domácí síti adresu počítače (např.
   `http://192.168.1.20:8081`), u veřejného nasazení jeho HTTPS adresu.
   Vydaná (release) verze aplikace z bezpečnosti povoluje jen HTTPS.

#### Ovládání

Dole je lišta se **čtyřmi záložkami** (stejný obsah jako web, jen přizpůsobený
úzkému displeji):

| Záložka | Co tam najdete |
|---|---|
| **Domů** | Celé hledání jako na webu: text, kategorie, řazení, cena, PSČ + okruh v km, tlačítko *Použít okolí* (s předvyplněním z profilu), *Hledat* a *Zrušit filtry*. Pod formulářem jsou **Naposledy zobrazené** inzeráty a výsledky (výchozí *Nejnovější inzeráty*). Karty nabízejí *Koupit nyní*, rychlý náhled, oblíbené a *Mám zájem*. |
| **Prodat** | Formulář pro vložení inzerátu (jen po přihlášení) se sbalitelnou připomínkou Google Lens. |
| **Oblíbené** | Uložené inzeráty — funguje i bez účtu, po přihlášení se oblíbené sloučí s profilem. Zobrazuje pokles ceny od uložení, nedostupné inzeráty a *Odebrat vše*. |
| **Více** | Profilový hub jako webové menu: jméno a avatar, nepřečtená upozornění a zprávy (s *Přečíst vše* a *Vše ›*), *Můj účet*, *Zprávy*, *Moje obchody*, *Oblíbené*, *Administrace* (jen administrátor), *Odhlásit*. Pro hosta *Přihlásit* a *Registrace*. Dole zůstává *Adresa serveru*. |

Původní samostatná záložka **Hledat** byla zrušena — web přesunul hledání přímo
na úvodní stránku, takže Android ho má na *Domů* stejně. Počet uložených
oblíbených je odznakem na záložce **Oblíbené**, nepřečtené zprávy a upozornění
na zlevnění dohromady na záložce **Více** (čítač se aktualizuje každých 20 s).

#### Nepřečtené zprávy a upozornění

- Číslo na záložce **Více** ukazuje, kolik máte nepřečtených konverzací
  a upozornění na zlevnění dohromady.
- Ve *Více* je inline seznam upozornění (zlevnění uložených inzerátů i nové
  zprávy) s tlačítky *Přečíst vše* a *Vše ›*; to otevře samostatnou stránku
  *Upozornění* se všemi položkami.
- V seznamu konverzací jsou nepřečtené označené tečkou **●**. Otevřením
  se konverzace označí jako přečtená.
- Počty se obnovují samy zhruba každých 20 sekund, dokud je aplikace
  otevřená. Když je aplikace zavřená, oznámení do telefonu (push) nechodí.

#### Vložení inzerátu

1. Záložka **Prodat**. Bez přihlášení přejde na přihlášení; nad DAC7 prahem
   (30 letošních inzerátů nebo 50 000 Kč) server vložení odmítne s odkazem
   *→ Přejít na Daňový profil*.
2. **Rychlé doplnění — Google Lens** je ve výchozím stavu sbalené. Po rozbalení
   nabídne jen odkaz *Hledat přes Google Lens* (otevře Lens v novém okně) a
   vysvětlení, že fotku nahrajete tam a název/popis zkopírujete zpět. Žádný
   iframe, skener čárových kódů, odhad ceny ani kategorie.
3. Vyplňte název, popis, cenu, kategorii, stav a město. Rozepsaný formulář se
   automaticky ukládá jako koncept (odděleně pro každý účet) a po návratu
   nabídne *Obnoven rozepsaný koncept z minula* se *Začít znovu*.
4. **Místo vyzvednutí** (volitelné) — vyberte jedním ze tří způsobů:
    - zadejte **PSČ** a klepněte *Najít*,
    - klepněte **Moje poloha** — aplikace požádá o přístup k poloze telefonu
      (můžete ho odmítnout a použít jiný způsob),
    - **klepněte do mapy** na místo, kde si věc kupující vyzvedne.

   Město a PSČ se podle vybraného místa doplní samy. Když se zvolené místo liší
   od profilu, aplikace nabídne jeho uložení do profilu (nebo *Nechat profil
   beze změny*). Bez polohy uvidí kupci jen město.
5. **Fotky** — až 10 fotek z galerie (JPEG/PNG/WebP, do 5 MB za soubor) přes
   vícevýběr; u každé je náhled, označení *HLAVNÍ*, mazání a šipky pro změnu
   pořadí. Fotky se nahrají až po potvrzení publikace.
6. **Pokračovat na náhled** — zobrazí skutečný náhled včetně fotek, ceny, údajů,
   popisu a mapy. *Publikovat inzerát* vytvoří inzerát a nahraje fotky jednu po
   druhé; při částečném selhání další klik pokračuje v nahrávání bez duplicity.
   Po úspěchu se otevře detail.

#### Úprava inzerátu

V detailu vlastního aktivního inzerátu klepněte **Upravit**. Změnit lze vše —
název, popis, cenu, kategorii, stav, město, místo vyzvednutí i fotky.

- **Nahrané fotky** se mažou hned po potvrzení (samostatný endpoint).
- **Nové fotky** se přidávají do fronty s náhledy a změnou pořadí; nahrají se
  až po uložení (s obnovou po částečném selhání).
- Tlačítko **Uložit změny** uloží pole i nové fotky; detail se po návratu sám
  obnoví.
- Místo vyzvednutí lze přesunout, případně použít polohu z profilu; úplně
  odebrat ho server u existujícího inzerátu neumí.
- Snížení ceny rozešle upozornění všem, kdo mají inzerát v oblíbených
  (stejně jako na webu).

#### Detail inzerátu a mapa

Detail má stejné pořadí jako web: galerie s náhledy a lightboxem (šipky,
počítadlo, pinch-zoom), titulek, popis v boxu, odznak zájmu a stavu, údaje,
cena, akce podle role a stavu (koupit, mám zájem, oblíbené, napsat, nabídnout
cenu, sdílení odkazu / WhatsApp / Google Lens), prodejce s hodnocením a odznaky,
upozornění na odstoupení od smlouvy, mapa *Poloha nabídky*, recenze s odpovědí
a námitkou, hodnocení po dokončeném nákupu, nahlášení a pro vlastníka úprava,
duplikace i smazání. Neaktivní inzerát už nelze koupit ani na něj reagovat.
Mapu posouváte a přibližujete prsty; bez souřadnic se zobrazí jen lokalita.

#### Chat

*Více → Zprávy* (nebo přímo ze detailu/rezervace) ukazuje seznam konverzací
s poslední zprávou, časem a tečkou nepřečtené. Otevřený rozhovor se sám obnovuje
každých 5 sekund, nabízí *Načíst starší zprávy*, tlačítko *Otevřít inzerát →*,
odesílání zpráv a **rychlé odpovědi podle role** (kupující vidí otázky na
dostupnost/slevu/předání, prodejce odpovědi). Tlačítko *Zpět* nejdřív zavře
rozhovor a vrátí vás do seznamu.

#### Můj účet, obchody, profil a administrace

- **Můj účet** odpovídá webu: přehled obchodů s DAC7 stavem, daňový profil
  předvyplněný z `/users/me/seller-info` (typ prodejce, jméno/příjmení, datum
  narození, adresa, PSČ, země, DIČ, IČO, IBAN s mod-97 kontrolou, čestné
  prohlášení), ověření obchodníka jen pro typ *Obchodník* (výběr dokladu,
  nahrání, stav a poznámka administrátora), *Moje inzeráty* se stránkováním
  a mazáním, *Uložené inzeráty*, *Oprávnění pro web* (souhlasy) a *Moje data* —
  export JSON přes systémové úložiště a smazání účtu.
- **Moje obchody** přebírá web `Deals.tsx`: souhrn prodejů/obratu/hodnocení,
  filtr *Vše / Nákupy / Prodeje*, potvrzení předání/prodeje, zrušení rezervace,
  inline hodnocení hvězdičkami po dokončení, právo spotřebitele na odstoupení
  od smlouvy u obchodníka (s deadlinem a dialogem pro důvod).
- **Veřejný profil** ukazuje hodnocení, odznaky, datum registrace, recenze
  s ověřeným nákupem, odpovědí a námitkou; vlastník vidí i přehled svého
  hodnocení a odkaz na obchody.
- **Administrace** je dostupná jen administrátorům a má vodorovné záložky
  stejných šesti sekcí jako web: moderační fronta (ponechat/odstranit),
  námitky (potvrdit/zamítnout s poznámkou), ověření obchodníků, uživatelé
  (hledání, blokace s povinným důvodem, odblokování), audit log (filtr podle
  akce) a DAC7 (rok, CSV/XML, souhrn i detail ke stažení přes systémové
  úložiště).

#### Odlišnosti oproti webu (Android)

- **Bez cookie banneru** — nativní aplikace nepoužívá cookies prohlížeče;
  souhlasy spravuje sekce *Oprávnění pro web* v účtu.
- **Oznámení při zavřené aplikaci** nechodí jako push; vše se dotahuje
  pollingem, dokud je aplikace otevřená.
- **Fotky** se vybírají z galerie zařízení (vícevýběr), nelze na ně přetáhnout
  soubor z počítače ani vložit ze schránky.
- **Google Lens** nejde vložit do iframe (Google posílá `X-Frame-Options`);
  rychlé doplnění je jen sbalitelná připomínka s odkazem a v detailu umí
  Android předat fotku nativní aplikaci Lens nebo otevřít Lens v prohlížeči.
- **Mapa** používá OpenStreetMap přes osmdroid místo Leafletu; ovládání je
  přizpůsobené dotyku.

## 7. Nasazení

Cílová sestava běží v Docker Compose: PostgreSQL (ParadeDB), **HashiCorp
Vault** (KEK pro šifrování), backend Spring Boot a web za nginx. Volitelně
se přidá Cloudflare tunel pro veřejný přístup.

### Služby

| Služba | Obraz | Port (host) | Health check |
|---|---|---|---|
| `db` | `paradedb/paradedb@sha256:…` (připnutý digest) | 5433 (jen loopback) | `pg_isready` |
| `vault` | `hashicorp/vault:1.18.5@sha256:…` | — (vnitřní `vault:8200`) | `vault status` neuzamčen |
| `backend` | build z `backend/` | 8081 (jen loopback) | `GET /health` obsahuje `UP` |
| `frontend` | build z `frontend/` | 3000 | hlavní stránka odpovídá |
| `cloudflared` | `cloudflare/cloudflared:2026.8.2@sha256:…` | — | `cloudflared tunnel ready` (profil `tunnel`) |

Backend startuje až po `db` **i** `vault` (condition: service_healthy), takže
smí být uvnitř spuštěný i při prvním startu na čistém stroji.

Tvrdnutí kontejnerů: backend/frontend/vault běží bez oprávnění roota,
s `cap_drop: ALL` (Vault navíc jen SETUID/SETGID pro su-exec), read-only
souborovým systémem (zapisovatelné jen volumy a tmpfs), limity paměti/CPU
a rotací logů (`json-file`, 10m × 3). Porty DB a backendu jsou publikované
jen na `127.0.0.1` — zvenku se k nim dostanete jen tunelem přes frontend.

### Vault — automatické nastavení při prvním startu

KEK (master klíč šifrování) žije ve Vault Transit a **nikdy neopustí Vault**.
Služba `vault` se při prvním startu **samo** postará o kompletní instalaci
(`vault-config/entrypoint.sh`, vše idempotentní):

1. `operator init` (1 unseal klíč),
2. unseal klíč uloží do named volumu `vault-secrets` (mimo repozitář —
   chrání je oprávnění Dockeru; volume má jen Vault),
3. odomkne server (běží jako uživatel `vault`, ne root; `disable_mlock` je
   nutný pro neběh s právy roota),
4. zaregistruje transit engine a klíč `VAULT_KEY_NAME` (výchozí `seller-profile-kek`), policy `app-transit`
   (jen `transit/encrypt|decrypt`) a AppRole `poslitodal-app` s `secret_id_ttl` 1 rok,
5. zapíše AppRole credentials do **samostatného** volumu `vault-approle`
   (`/vault/approle/approle.env`) — backend má připojený jen tenhle volume,
   root token ani unseal klíč nikdy nevidí (`backend/entrypoint.sh`),
6. dočasný root token z init po dokončení bootstrapu **odvolá** a smaže
   (nový nouzový lze kdykoli vygenerovat přes `vault operator generate-root`).

Rotace AppRole secretu (cca 1× ročně): smažte `approle.env` ve volumu
`vault-approle` (přes dočasný kontejner), restartujte Vault (vygeneruje nový)
a backend. Obrazy jsou připnuté digesty (`paradedb@sha256:…` apod.) —
změna ParadeDB image vyžaduje ověření pg_dump/restore.

Stačí tedy `docker compose up`. Ruční skript se již nepoužívá — klíče
se nezapisují do `.env`, vše řeší entrypointy kontejnerů.

Komunikace backend↔Vault běží přes HTTP **jen uvnitř privátní Docker sítě**
(port 8200 se nikdy nepublikuje ven; aplikace při HTTP adrese varuje v logu).
Pro jiné než lokální nasazení použijte HTTPS adresu Vaultu. Lokální KEK
soubor (`KEK_LOCAL_FILE`, DEGRADED režim bez šifrování DEK) odmítne aplikace
v produkčním profilu (`prod`) při startu.

> **Záloha:** unseal klíč uložte mimo repozitář:
> `docker exec bazar-vault cat /vault/secrets/unseal.key`.
> Bez něj se Vault neotevře a zašifrovaná data budou nevratně ztracena.
> Stav Vaultu přežije restart (file storage ve svazku `vault-data`), takže
> `docker compose up` po restartu hostitele stačí — unseal dělá
> `vault-config/entrypoint.sh` z `.env` nebo z `vault-secrets`.

Stav šifrování zobrazuje `GET /admin/encryption/status` (vyžaduje
administrátora). Rotace DEK: `POST /admin/encryption/rotate-dek`.

### Konfigurace

Všechno se nastavuje přes `.env` (šablona v `.env.example`):

| Proměnná | Výchozí | Popis |
|---|---|---|
| `POSTGRES_USER` / `POSTGRES_PASSWORD` / `POSTGRES_DB` | `bazar` | Přihlášení do DB |
| `POSTGRES_PORT` | `5433` | Hostitelský port DB |
| `BACKEND_PORT` | `8081` | Hostitelský port API |
| `FRONTEND_PORT` | `3000` | Hostitelský port webu |
| `VITE_API_URL` | `/api` | Relativní adresa API **zkompilovaná do buildu webu** (nginx proxy na backend); absolutní hodnotu volte jen pro provoz mimo tuto proxy |
| `JWT_SECRET` | výchozí jen pro vývoj | ≥ 32 bajtů, používá se k podpisu tokenů |
| `CORS_ORIGINS` | `http://localhost:3000,http://127.0.0.1:3000` | Povolené originy (oddělené čárkou) |
| `VAULT_ENABLED` | `true` | Volitelné; `false` + `KEK_LOCAL_FILE` = dočasný lokální KEK (jen dev/test, hlásí DEGRADED) |
| `VAULT_ROLE_ID` / `VAULT_SECRET_ID` | prázdné | Volitelné, jen migrace/override; nová instalace je nepotřebuje — Vault je vygeneruje a backend si je načte z `vault-approle/approle.env` |
| `VAULT_KEY_NAME` | `seller-profile-kek` | Volitelné; název transit klíče (KEK) — stejnou hodnotu použije Vault při bootstrapu i backend |
| `VAULT_UNSEAL_KEY` / `VAULT_ROOT_TOKEN` | prázdné | Volitelné, jen migrace existujících instalací; nová instalace je nepotřebuje (Vault si klíče uloží do `vault-secrets`) |
| `RATE_LIMIT_ENABLED` | `true` | Vypnutí limitů (jen testy) |
| `RATE_LIMIT_*` | dle tabulky v kapitole REST API | Limity na zápisy (okno 60 s) |
| `APP_DB_PASSWORD` | — | Heslo runtime role `bazar_app` (bez DDL práv; migrace běží jako `POSTGRES_USER`) |
| `EMAIL_BLIND_INDEX_KEYS` | — | `1:<base64 32B>[,2:...]` HMAC klíče pro e-mailový blind index |
| `RETENTION_DAC7_YEARS` | `10` | Retence DAC7 archivu (5–10 let) |
| `RETENTION_SALE_CONTENT_DAYS` | `90` | Smazání fotek/chatů po prodeji (30–180 dní) |

#### Produkční hodnoty

```bash
openssl rand -hex 32                    # → JWT_SECRET (případně FILE_SIGNING_SECRET)
printf '1:'; openssl rand -base64 32    # → EMAIL_BLIND_INDEX_KEYS
```

Data se šifrují DEK-em z Vaultu (viz „Vault — první nastavení").
DB, backend, Redis ani Vault nepublikují port do sítě. Veřejný přístup jde
pouze přes TLS 1.3 Cloudflare tunel; přímé porty frontendu/backend jsou jen
na `127.0.0.1`. Volume `pgdata` musí být na šifrovaném disku (LUKS nebo
cloudové šifrování).

> **Rotace klíčů:** live DEK se rotuje automaticky ročně (a ručně přes
> `POST /admin/encryption/rotate-dek`), stará data se čtou dál podle `key_id`.
> KEK se ve Vaultu rotuje automaticky ročně (`auto_rotate_period`). DAC7
> cohort klíče se neroztáčejí – po uplynutí retence se kryptograficky zničí.

> **Externí databáze / nová role:** čerstvý `pgdata` vytvoří roli `bazar_app`
> automaticky (`db-init/01-app-role.sh`). U existující DB je potřeba jednou
> ručně vytvořit roli a granty (stejné příkazy jako v tomto skriptu) a nastavit
> `APP_DB_PASSWORD`; Liquibase i nadále běží jako owner (`POSTGRES_USER`).

### Upgradování existující instalace s daty

Pokud už stack běží (máte `pgdata` s daty) a přebíráte změny s envelope
šifrováním, stačí:

```bash
git pull
docker compose up --build -d          # „--build" je povinný — mění se obrazy backendu a frontendu
```

Nový `vault-config/entrypoint.sh` dorazí s pull-em a při startu Vaultu:
- odomkne existující server (unseal klíč z `.env` nebo z `vault-secrets`),
- **doplní chybějící** transit klíč, policy a AppRole — existující klíče
  nepřepisuje,
- vygeneruje `vault-approle/approle.env`, pokud v `.env` chybí AppRole
  credentials. Pokud ale dříve existovaly hodnoty v `.env`, mají přednost
  a zůstanou v platnosti.

Co se stane **samo při startu backendu** (v DB netřeba nic měnit ručně):

1. **Liquibase** provede `V11` — tabulka `data_encryption_keys`.
2. **Bootstrap DEK-u** — vygeneruje DEK, zabali přes Vault Transit a uloží
   (v logu: `Bootstrap DEK: vložen první aktivní DEK id=1`).

Stávající `pgdata` volume se **nedotkne** — data zůstávají, mění se jen forma
uložení.

#### Ověření po upgradu

```bash
curl -H "Authorization: Bearer $TOKEN" http://localhost:8081/admin/encryption/status
```

Očekávejte `"kekProvider": "vault-transit(seller-profile-kek)"` a aktivní DEK
(`activeKeyId`).

> **Auto-rotace KEK na existujícím Vaultu:** nová instalace si
> `auto_rotate_period=8760h` nastaví sama při bootstrapu. U staršího Vaultu,
> kde byl root token po bootstrapu odvolán, je potřeba jednorázově získat root
> token (`vault operator generate-root`) a nastavit
> `vault write transit/keys/seller-profile-kek/config auto_rotate_period=8760h`.
> Roční rotace live DEK v aplikaci a nová role `bazar_app` proběhnou samy.

#### Na co si dát pozor

- **Nikdy nespouštějte `docker compose down -v`** před upgradem — smazalo by
  i data (`pgdata`, `vault-data`, `vault-secrets`, `vault-approle`). Stačí běžný `down`.
- **Zálohujte `VAULT_UNSEAL_KEY`** mimo repo — je to jediné, co nelze přijít
  zpět, pokud se ztratí (`docker exec bazar-vault cat /vault/secrets/unseal.key`).

### První spuštění

```bash
cp .env.example .env                # povinné hodnoty: POSTGRES_PASSWORD, APP_DB_PASSWORD,
                                    # JWT_SECRET, EMAIL_BLIND_INDEX_KEYS
$EDITOR .env
docker compose up --build -d
docker compose ps                   # čekejte na „healthy" (včetně vault)

curl http://localhost:8081/health
# {"status":"UP","db":"UP"}
curl -o /dev/null -w "%{http_code}\n" http://localhost:3000/
# 200
```

Vault se inicializuje a nastaví **sám při prvním startu** — v logu uvidíte
`[vault-entrypoint] Vault inicializován (první spouštění)…` a
`[vault-entrypoint] AppRole 'poslitodal-app' nastavena…`. Unseal/root klíče
se ukládají do volumu `vault-secrets` a AppRole credentials do `vault-approle`,
odkud si je backend načte — žádný ruční skript ani zápis do `.env` není potřeba.

Při prvním startu backendu se provede bootstrap DEK-u (přes Vault transit) —
v logu uvidíte `Bootstrap DEK: vložen první aktivní DEK id=1`. Kontrola stavu:

```bash
# vyžaduje administrátora:
curl -H "Authorization: Bearer $TOKEN" http://localhost:8081/admin/encryption/status
```

Migrace (Liquibase) se spustí automaticky při startu backendu. Kontrola:

```bash
docker compose exec db psql -U bazar -d bazar -c "select id from databasechangelog;"
```

### Administrátor a role

Registrace vždy vytvoří běžného uživatele bez rolí. Role se přidělují v
`user_roles` (`SUPPORT`, `COMPLIANCE`, `FINANCE`, `ADMIN`) – první admin ručně
v DB, další uživatele už přes `PUT /admin/users/{id}/roles` nebo tlačítka v
sekci Uživatelé (jen role `ADMIN`):

```sql
INSERT INTO user_roles(user_id, role)
SELECT id, 'ADMIN' FROM users WHERE email = 'vas@email.cz';
```

Po ruční změně v DB se znovu přihlaste. Změna přes API sama zvýší
`auth_version`, zneplatní staré tokeny a okamžitě propíše nové role.
`ADMIN` spravuje role a šifrování, ale sám nevidí KYC ani DAC7; k tomu je
potřeba `COMPLIANCE` (doklady, audit) a `FINANCE` (DAC7 výkazy); moderaci a
uživatele spravuje `SUPPORT`.

### Vývoj

#### Web

```bash
cd frontend
npm install
npm run dev          # http://localhost:5173
```

Vite načítá API z `VITE_API_URL` (`.env` v kořeni repozitáře).

#### Backend

```bash
./backend/mvnw.sh -DskipTests compile        # jen kompilace
./backend/mvnw.sh spring-boot:run            # lokální běh
```

Bez běžícího Postgres v lokálním prostředí nepomůže — buď nechte Compose
spuštěný a směřujte datasource na `localhost:5433`, nebo spusťte celý
stack v Dockeru.

#### Android

```bash
cd android
./gradlew :app:installDebug        # na připojené zařízení
./gradlew :app:testDebugUnitTest    # unit testy
./gradlew :app:connectedDebugAndroidTest   # UI testy (běžící emulátor)
```

Adresa API je defaultně `http://10.0.2.2:8081` (hostitel z pohledu
emulátoru); na fyzickém telefonu ji přepište v aplikaci.

### Cloudflare tunel (volitelné)

Sekce `cloudflared` v `docker-compose.yml` vystavuje web i API přes tunel.
Běží jen s compose profilem (výchozí `docker compose up` ji **nestartuje**),
a cesta k JSON credentials se předává přes `.env`:

```bash
# .env: CLOUDFLARED_CRED_FILE=/cesta/k/<tunnel-id>.json
docker compose --profile tunnel up -d cloudflared
docker compose --profile tunnel logs cloudflared
```

Potřebuje přihlášení (`cloudflared tunnel login`), vytvoření tunelu
a konfiguraci v `cloudflared.yml` (hostname + tunnel ID). TLS ukončuje
Cloudflare na hraně; originál tunelu je HTTP uvnitř Docker sítě. Web přes
`/api` proxy funguje za tunelem bez dalších změn (CORS jen pro přímé
volání backendu mimo proxy).

### Zálohy a obnova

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
Samotný klíč nestačí: zálohujte **spolu s ním i obsah volumů `vault-data`**
(šifrovaný stav Vaultu vč. transit klíče) a `vault-secrets`, jinak je KEK
ztracený i s klíčem. Zálohu ukládejte šifrovaně mimo hostitele a obnovu
občas vyzkoušejte na čistém projektu (`docker compose -p obnova up`).

### Řešení problémů

| Projev | Příčina a řešení |
|---|---|
| Vault `unhealthy` | Je zamčený — zkontrolujte `docker compose logs vault` (chyba unseal klíče?) a `docker exec bazar-vault cat /vault/secrets/unseal.key` |
| Backend čeká na `approle.env` / hlásí chybějící Vault credentials | Vault se nepostavil — viz logy `docker compose logs vault`; bootstrap selže jen bez root tokenu (ztratila se `vault-secrets/root-token` i `VAULT_ROOT_TOKEN`) |
| Backend startuje v DEGRADED | Vault nedostupný a `KEK_LOCAL_FILE` není nastaven → doplňte AppRole credentials nebo pusťte Vault |
| Dešifrace hlásí chybu u konkrétního pole | Blob poškozený nebo DEK ztracen — pole zůstává nečitelné, hlásí se hluboko (žádný tichý fallback) |
| Backend nenastartuje, hlásí chybějící proměnné | Doplňte je v `.env` (viz tabulka výše) |
| `/health` vrací `db: DOWN` | DB se ještě migruje — chvíli počkejte a zkontrolujte `docker compose logs db` |
| Web volá API, ale CORS hlásí chybu | Nastavte `CORS_ORIGINS` na skutečný origin webu |
| Přihlášení vrací 401 po chvíli | Access token platí 15 min; klient ho sám obnoví. Při trvalém problému zkontrolujte shodu `JWT_SECRET` mezi restarty |
| Frontend 404 na podstránkách | nginx vrací `index.html` (`try_files`) — viz `frontend/nginx.conf` |
| Změna `VITE_API_URL` se neprojeví | Proměnná se zapisuje do buildu; nutný `docker compose build frontend` |
| Registrace hlásí limit | Zapnutý rate limit 5/min na IP — normální chování, chvíli počkejte |
| Gradle: nepodporovaná verze Javy | Gradle 8.10 potřebuje JDK 17 |

## 8. Nařízení a shoda s legislativou

Cílem je bazar, který může reálně provozovat v ČR. Tento dokument popisuje,
které požadavky zadání jsou splněny, kde jsou hranice a proč.

**Upozornění:** tento dokument je studentská práce, nikoli právní poradenství.
Skutečný provoz vyžaduje právní přezkum a případně notáře.

---

### Shrnutí

| Oblast | Právní základ | Jak je to v systému řešeno |
|---|---|---|
| Spotřebitelská práva | § 1829 a násl. OZ | Snapshot typu prodejce, 14denní lhůta, tlačítko odstoupení |
| Ověřování obchodníků | Nařízení EU 2022/2065 (DSA) + zákon o obchodní registraci | IČO, doklad, čestné prohlášení, schválení administrátorem |
| Daňové hlášení | Směrnice 2011/16/EU (DAC7), implementace v DZ | Automatický roční výkaz CSV/XML, práh pro reportovatelnost |
| Ochrana osobních údajů | GDPR | Souhlasy, export, soft-delete, šifrování, minimalizace |
| Moderace obsahu | DSA + zákon o kybernetické bezpečnosti | Vlastní fronta s prioritou důvěryhodných hlásičů, audit |
| Spotřebitelské informace | § 1699 OZ a navazující | `rights-info` s českým vysvětlením v detailu inzerátu |

---

### 1. Ochrana spotřebitele

#### Právo odstoupení od smlouvy

§ 1829 OZ dává spotřebiteli právo odstoupit od smlouvy **bez udání důvodu
do 14 dní** od jejího uzavření. U nákupu od podnikatele je toto právo
základní součástí každé smlouvy.

Implementace:

1. **Neměnný snapshot typu prodejce.** `listings.seller_type_snapshot` a
   `transactions.seller_type_snapshot` se zapíšou při vložení inzerátu
   a při rezervaci. Kdyby prodejce později změnil profil z obchodníka na
   soukromníka, právo kupce se tím **neodstraní** — právní vztah vznikl v okamžiku
   prodeje.
2. **Informační závazek.** `GET /listings/{id}/rights-info` vrací
   `{withdrawalApplies, sellerType, explanationCs}`; web i mobil zobrazují
   znění s odkazem na § 1829 a § 1837 (výjimky).
3. **Uplatnění práva.** `POST /transactions/{id}/withdraw` — jen kupující, jen
   u obchodníka, jen do 14 dní od `completed_at`. Kontrola lhůty je na serveru
   (`TransactionService.withdraw`), tlačítko v UI se objeví jen když je nárok
   skutečně uplatnitelný (`GET .../withdrawal-rights`).
4. **Důsledek.** Stav `withdrawn` je odlišný od `completed`, takže odstoupený
   obchod **nespadne do daňového výkazu** ani do příjmů prodejce.

#### Vyloučení práva u soukromé osoby

Právo odstoupení je zákonné právní jednání typické pro podnikatelskou činnost;
u prodeje mezi fyzickými osobami (soukromá osoba nepodniká) se neuplatní,
pokud o tom strany výslovně nepojednají jinak. Systém proto u soukromých
prodejců právo nehlásí a místo toho výslovně vysvětluje, že se neuplatní.
Nejde o obcházení zákona, ale o jeho **řádné poskytnutí informací** — účastník
transakce tak dostane věcně správné poučení.

#### Spotřebitelské informace a e-shopy

Zákon o právech spotřebitelů (§ 1699 a násl. OZ po novelách) vyžaduje
před uzavřením smlouvy sdělit řadu údajů — mimo jiné **identifikaci
prodejce, celkovou cenu včetně daní a poplatků, způsob platby, dodací
podmínky a právo na odstoupení**. Aplikace tyto údaje zobrazuje v detailu
inzerátu (prodejce s hodnocením, cena ve výši `priceCzk`, lokalita,
informace o odstoupení). Zbývající náležitosti — zejména způsob dodání a
platební podmínky — jsou předmětem dohody v chatu, což odpovídá povaze
fyzického předání a je to běžná praxe obdobných bazarů.

---

### 2. Ověřování obchodníků (DSA)

Článek 30 nařízení 2022/2065 (Digital Services Act) vyžaduje, aby platformy
podporující **prodej zboží nebo služeb** ověřovaly **podnikatele (obchodníky)**
a získaly od nich identifikační údaje. Česká právní úprava navazuje
na směrnici o vytváření trhu (OM) a na zákon o obchodní registraci.

Postup v systému:

1. **Prodej deklaruje typ** (`users.seller_type`) — soukromník / obchodník.
2. **Obchodník poskytne údaje**: IČO (do `seller_tax_profile.ico`, šifrovaně),
   adresu, prohlášení, že nejde o spotřební zboží (`self_cert`), a **kopii
   dokladu totožnosti** (šifrovaně v samostatné tabulce `kyc_documents`).
3. **Administrátor rozhodne**: `POST /admin/verifications/{userId}/approve|reject`.
4. **Rozhodnutí je evidováno** (`verification_status`, `verified_by`,
   `verified_at`, `verification_note`) a zobrazuje se jako odznak
   **✓ Ověřený obchodník**.

Bezpečnostní hlediska:

- **Obsah dokladu se veřejně nezobrazuje** a API ho nevrací; je dostupný jen
  pro rozhodnutí v administraci.
- **Rozhodnutí nelze vydat dvakrát** — o tom rozhoduje stav
  `verification_status`, ne klient.
- **Nahraný doklad lze přijmout jen u obchodníka** (`422 NOT_A_TRADER`).
- **Jde o minimum**, nikoli o úplné KYC. U vysokých objemů by bylo nutné
  doplnit kontrolu insolvenčního rejstříku; zadání rozsah nepožaduje.

---

### 3. Daňové hlášení (DAC7)

Směrnice DAC7 ukládá platformám poskytujícím služby zprostředkování
obchodů mezi **podnikateli** povinnost identifikovat tyto transakce a
předat příslušnému finančnímu orgánu údaje o prodejci a transakci.

Implementace:

- **Rozsah.** Výkaz zahrnuje obchody dokončené v daném roce se stavem
  `completed` a se snapshotem prodejce `trader`. Stav `withdrawn` je
  odstoupený obchod a je výslovně vyřazen.
- **Prah reportovatelnosti.** 30 prodejů **nebo** 50 000 Kč obratu v roce.
  Odpovídá prahu směrnice (30 prodejů / 2 000 € při orientačním kurzu
  25 Kč/€ — viz `SellerService.DAC7_*`).
- **Obsah.** Jméno, e-mail, DIČ, IČO, IBAN, počet prodejů a součet částek.
  Detailní varianta navíc obsahuje jednotlivé prodeje s datem, částkou
  a typem prodejce.
- **Formáty.** CSV (oddělený středníkem, se escapováním) a XML
  (s escapováním značek). Jde o provozní výstup pro kontrolu před odevzdáním,
  nikoli o podání přes technický portál — to zůstává na provozovateli.
- **Automatizace.** Každý **5. ledna ve 3:00** (`Dac7Scheduler`) se výkaz
  sestaví a jeho vyhotovení zapíše do audit logu.
- **Souhrn pro dashboard** — `GET /admin/dac7/summary?year=` vrací počty a
  částky bez nutnosti stahovat soubor.

Údaje jsou dostupné výhradně administrátorovi a každé stažení exportu
je evidováno.

---

### 4. Ochrana osobních údajů (GDPR)

#### Právní základ

| Účel | Právní základ |
|---|---|
| Vedení účtu a provoz bazaru | Plnění smlouvy / oprávněný zájem |
| Daňový profil a výkazy | **Zákonná povinnost** (ohlašovací povinnost DAC7) |
| Marketing | **Souhlas** |
| Cookies a analytika | **Souhlas** |

#### Implementace práv

| Právo | Jak je řešeno |
|---|---|
| Právo na přístup | `GET /users/me/export` — všechny non-DAC7 osobní údaje (bez limitu řádků, stránkovaně); DAC7 data jsou v exportu výslovně vysvětlena |
| Právo na opravu | `PATCH /users/me/seller-info`, editace profilu |
| Právo na výmaz | `DELETE /users/me` — smaže živý profil, KYC, zprávy, recenze, oblíbené, rezervace a osobní obsah; DAC7-required data nejdřív archivuje |
| Právo na přenositelnost | Totéž co export — strojově čitelný JSON |
| Právo na vznesení námitky | `POST /consents` — záznam souhlasu a jeho změn |
| Právo na omezení zpracování | `users.processing_restricted_at` + `PUT /admin/users/{id}/restriction` (COMPLIANCE); blokuje nové souhlasy a je součástí exportu |

#### Zásady, které dodržujeme

- **Minimalizace.** Veřejné endpointy (`/users/{id}`, `/users/{id}/badges`)
  **nikdy nečtou daňový profil** — vracejí ID, zobrazované jméno, typ prodejce
  a odznaky.
- **Šifrování.** Jméno, datum narození, adresa, DIČ, IČO a IBAN (a obsah
  dokladu totožnosti) jsou šifrované **envelope schématem** — viz kapitola
  „Šifrování citlivých údajů" níže. Klíče nikdy neopustí Vault ani
  prostředí aplikace; v kódu žádný klíč není.
- **Export bez daňových údajů.** GDPR export záměrně neobsahuje daňový
  profil, KYC doklad ani DAC7 záznamy — ty mají jiný právní základ (zákonná
  povinnost) a jinou zadržovací dobu; export to výslovně uvádí.
- **DAC7 má přednost před výmazem.** Pro prodejce s dokončenými prodeji se
  před výmazem účtu zajistí DAC7 archiv (identita prodejce + prodeje pro
  daný rok) a KYC se přesune pod roční cohort klíč. Živý účet, daňový profil,
  e-mail, jméno, adresa, zprávy, fotky, recenze, rezervace a další non-DAC7
  obsah se poté nevratně odstraní. Uživatel bez dokončených prodejů nemá DAC7
  hold → maže se vše včetně KYC. Zůstává jen pseudonymní tombstone řádek
  kvůli referenční integritě a audit log.
- **Kryptografické vymazání.** DAC7 archiv je šifrovaný ročním cohort DEK;
  po uplynutí retence (výchozí 10 let od konce daňového roku) retention job
  smaže archivní řádky i KYC obsah a označí klíč `destroyed` + smaže
  `wrapped_dek`, čímž se data stanou nečitelnými.
- **Fotky a chaty.** Po dokončeném prodeji se fotky inzerátu a konverzace
  mažou po 90 dnech (konfigurovatelné 30–180); otevřená hlášení/spory mají
  legal hold. Transakce zůstávají jako DAC7 důkaz.
- **KYC v samostatné tabulce.** Dokumenty jsou envelope-šifrované v
  `kyc_documents.content_enc` (mimo živý `seller_tax_profile`); admin je
  zobrazí jen přes auditovaný endpoint `/admin/verifications/{userId}/document`
  s rolí `COMPLIANCE`.
- **Souhlasy se evidují.** Každé rozhodnutí o souhlasu je zapsáno do
  `consents` s časovým razítkem — doklad splnění informační povinnosti.
- **Bez cookies před odsouhlasením.** Banner souhlasu je první věcí, kterou
  stranka načte; bez odpovědi se žádné analytické cookies nenasazují.

#### Šifrování citlivých údajů (envelope schéma DEK/KEK)

Citlivé údaje daňového profilu (`seller_tax_profile`) se šifrují
**dvouúrovňovým schématem** (stejný envelope formát jako dřív, bez AAD):

- **DEK (data encryption key)** — 32b náhodný klíč AES-256-GCM, kterým se
  přímo šifrují hodnoty ve sloupcích (jméno, datum narození, adresa, DIČ,
  IČO, IBAN). DEK se generuje v aplikaci a **nikdy se neukládá v otevřené
  podobě** — uložen je jen zabalený (wrapped) verzí master klíče. Live DEK
  se automaticky rotuje každý rok (nová data → nový klíč, stará zůstávají
  čitelná přes `key_id`); DAC7 archiv má samostatný roční cohort DEK.
- **KEK (key encryption key)** — master klíč, který žije **výhradně ve
  Vault Transit** (`transit/keys/seller-profile-kek`, typ `aes256-gcm96`).
  Aplikace ho nikdy nevidí — smí jen volat `transit/encrypt` a
  `transit/decrypt`. Vault kryptograficky zaručí, že klíč nejde importovat
  ani exportovat (`exportable = false`).

**Formát záznamu.** Každé šifrované pole je blob `[key_id 8B][IV 12B][ct+tag]`:

- `key_id` — identifikátor DEK, pod kterým byla data zašifrována. Umožňuje
  **rotaci klíčů bez přepsání starých dat** — každý sloupec si nese svoji
  verzi klíče a při čtení se podle `key_id` dohledá správná DEK.
- `IV` — 12b náhodné initialization vector na každý zápis (GCM vyžaduje
  unikátní IV pod týmž klíčem).
- `ct+tag` — šifrový text s autentikačním tagem (16B). Porušení integrity
  se při dešifraci **hlásí chybou** — žádný tichý fallback.

**Rotace DEK.** `KeyRegistryService` drží aktivní DEK v paměti s TTL keší
(5 minut). Roční scheduler (a ručně `POST /admin/encryption/rotate-dek`)
vygeneruje nový DEK, zabalí ho přes KEK a nová data se šifrují novou DEK;
stará data se čtou dál podle svého `key_id`. KEK se ve Vaultu automaticky
rotuje ročně (`auto_rotate_period=8760h`), staré verze dál dešifrují staré
wrapped DEK. Zničený DAC7 cohort klíč už nic nedešifruje.

**Dostupnost a selhání.** Pokud je Vault nedostupný, aplikace startuje v
režimu DEGRADED s dočasným lokálním klíčem (`KEK_LOCAL_FILE`, jen pro
dev/test) a selhání hlásí. Za běhu selhání dešifrace (poškozený blob,
ztracený klíč) **není hlášeno potichu** — vyvolá výjimku a operace spadne,
aby se data nikdy nepředala v nečitelné podobě.

**Záloha klíčů.** Bez unseal klíče Vaultu (`VAULT_UNSEAL_KEY`, mimo repozitář
v `.env` a v záloze) se Vault neotevře a zašifrovaná data jsou nevratně
ztracena. Zálohování je popsáno v kapitole Nasazení tohoto dokumentu.

---

### 5. Moderace obsahu

Systém implementuje mechanismus oznamování a odstahování obsahu podle
článku 17 DSA:

- **Vlastní oznamovací mechanismus.** `POST /moderation/reports` — uživatel
  označí inzerát, recenzi či chat se zadaným důvodem.
- **Důvěryhodné oznamovatele** rozhoduje **server**: administrátor nebo uživatel
  s nejméně třemi potvrzenými hlášeními (`trusted_flagger`). Klient to
  nemůže ovlivnit.
- **Prioritizace.** Fronta řadí důvěryhodné hlásiče nahoru
  (`reports_status_idx`), u velkých platforem by následovalo časové
  pořadí.
- **Rozhodnutí a odstranění.** `approve` (ponechat) nebo `remove`
  (inzerát → `removed`, recenze → skrytá, chat → konverzace skrytá přes
  `hidden_at`). Rozhodnout lze jen o otevřeném hlášení (jinak
  `409 REPORT_ALREADY_DECIDED`); hlášení neexistujícího obsahu vrací
  `404 TARGET_NOT_FOUND`. **Každé rozhodnutí jde do auditu** včetně toho, kdo ho vydal.
- **Uživatelská smlouva (podmínky užívání).** V tomto rozsahu neimplementováno;
  pro komerční provoz by byla podmínkou. Uvedeno jako známé omezení.

---

### 6. Elektronické platby a smlouvy

Naplňujeme sjednocenou smlouvu — tzv. smlouva o přechodu vlastnictví věci
za protiplnění (ustanovení § 2131 a § 2132 OZ), uzavřenou přijetím
objednávky. Rezervace a následné potvrzení obchodu jsou její součástí.

**Bezhotovostní platba je záměrně mimo rozsah zadání.** Aplikace nepracuje
s platební bránou ani neuchovává peníze — platba se dohaduje na předání
přímo mezi účastníky. Tím se vyhýbáme nutnosti licencovat platební službu
a odpovídáme tomu, jak fungují srovnatelné C2C bazarové platformy.

---

### 7. Známé omezení

Otevřeně uvádíme, co systém **neřeší**:

1. **Uživatelská smlouva (podmínky užívání)** (DSA čl. 3) — chybí.
2. **Úplné KYC** — ověřujeme IČO a doklad, ne kontrolujeme insolvenční
   rejstřík.
3. **Odesílání zákonného výkazu technickým portálem** — systém výkaz připraví,
   podání provede provozovatel.
4. **Reklamace a řešení sporů** — mimo rozsah; jako obdobné platformy
   funguje odstoupení od smlouvy a moderační fronta.
5. **Přepočet kurzu** pro práh 2 000 € je orientační (25 Kč/€); v plném
   provozu by se použil úřední kurz ČNB.

---

### 8. Shrnutí opatření

**Prevence problémů:** daňový profil povinný nad DAC7 prahem (30 inzerátů / 50 000 Kč ročně, obchodník vždy), moderace
vlastního obsahu, důvěryhodní oznamovatelé, audit každého rozhodnutí, limit
pokusů proti zneužití, blokace účtů, šifrování osobních údajů, zálohovaný
klíč.

**Detekce problémů:** hlášení uživatelů, recenze a jejich námitky, audit log,
přehled obchodů pro prodejce, souhrn DAC7 pro administrátora, export dat
uživatelem.

**Řešení problémů:** rozhodnutí moderace s odstraněním, námitky na hodnocení
s rozhodnutím administrátora, potvrzení nebo zamítnutí odstoupení, blokace
účtů, oprava nebo smazání dat na vyžádání.

## 9. Zadání, návrh a stav implementace

Tato kapitola shrnuje tři historické pracovní podklady, které tento dokument
nahrazuje: zadání semestrální práce (`zadani_c2c_bazar.odt`), návrhovou
dokumentaci (původně `yearpro_doc.typ`, kompilovanou jako
`design/design_doc.pdf`) a popis projektu s přehledem plnění (původně
`projekt_popis.typ` a `implementace_prehlad.typ`). Původní znění zůstává
v historii gitu; níže jsou jen body, které mají trvalou hodnotu. Konkrétní
odkazy na řádky kódu z původního „přehledu plnění“ už dnes nejsou spolehlivé
a byly proto vynechány.

### Zadání semestrální práce

Cílem bylo vytvořit moderní C2C bazar použitého zboží, kde prodej mezi lidmi
funguje jednoduše, rychle a bezpečně, s jedním REST API pro web i mobil,
rozlišením rolí prodejce / kupec / administrátor a návrhem v souladu
s českou a evropskou legislativou (ochrana spotřebitele, ověřování
obchodníků, daňový reporting, ochrana osobních údajů).

Požadovaná funkcionalita:

1. **Inzeráty a katalog** — vystavení inzerátu s fotografiemi, katalog
   s chytrým vyhledáváním včetně okolí, mapa a detail inzerátu, přehled
   obchodů prodejce.
2. **Komunikace a rezervace** — chat kupec↔prodejce, rezervace na jedno
   kliknutí, nabídka vlastní ceny, upozornění na zlevnění oblíbených inzerátů.
3. **Recenze a hodnocení** — hodnocení prodejce po dokončeném obchodu
   (ověřené recenze), odznaky pro poctivé obchodníky, námitky proti hodnocení.
4. **Administrace a legislativa** — správa systému, hlášení uživatelů,
   příprava zákonných výkazů včetně DAC7.

Technické požadavky zadání: web React + TypeScript + Vite + TailwindCSS
s Leaflet; mobil Android v Kotlinu s Retrofit; server Java + Spring Boot
s jedním REST API; role a oprávnění; JWT, hashování hesel a šifrování
citlivých údajů; relační PostgreSQL s fulltextovým vyhledáváním
i vyhledáváním podle polohy; unit a integrační testy; nasazení přes Docker
Compose včetně health checků.

Kritéria hodnocení zadání: splnění funkcionality, kvalita kódu,
uživatelská přívětivost, rozlišení rolí a oprávnění, zohlednění legislativy
a kvalita dokumentace včetně uživatelské příručky.

### Původní návrh (historie)

Původní návrhová dokumentace popisovala cílovou architekturu ve stavu
u migrací V1–V2: React/JWT ↔ Spring Boot ↔ Android/Retrofit, PostgreSQL
s `pg_search` + `earthdistance` + `bytea`, roční cron pro DAC7 a moderaci,
vrstvy controller → service → repository, Liquibase jako vlastník schématu,
JWT access 15 min + refresh 30 dní, `citext` e-maily, snapshoty typu
prodejce na inzerátu i transakci, zprávy v plaintextu kvůli moderaci
(přenos přes TLS) a oddělenou tabulku daňového profilu šifrovanou AES-GCM,
ze které veřejné endpointy nikdy nečtou.

Z právního minima návrh vycházel z DAC7 (sběr a roční report prodejních
dat, práh 30 prodejů / 2 000 €), DSA čl. 30 (ověřování obchodníků —
IČO + doklad + čestné prohlášení), oznamovacího mechanismu DSA
(trusted flaggers, takedown s auditem), GDPR (souhlasy, export,
soft-delete s retencí DAC7) a práva spotřebitele na odstoupení
(§ 1829 OZ, jen obchodník → spotřebitel). Aktuální stav těchto oblastí
popisuje kapitola [Nařízení a shoda s legislativou](#8-nařízení-a-shoda-s-legislativou).

### Stav implementace vůči návrhu a zadání

Souhrn původního přehledu plnění (ověřeno čtením kódu v době vzniku;
dnes už jen orientační):

- **Splněno:** celé zadání včetně pozdějších rozšíření — upozornění na
  zlevnění, námitky proti hodnocení, odznaky z historie obchodů,
  ověřování obchodníků, právo na odstoupení, přehled obchodů, daňové
  výkazy DAC7 (CSV/XML, agregace i detail), správa systému (audit,
  uživatelé, blokace).
- **Navíc nad rámec zadání:** oblíbené inzeráty na profilu včetně
  sledování ceny od uložení, odhad kategorie a mediánu ceny
  (`/listings/suggest`), počet zájemců o inzerát, geokódování PSČ
  a reverzní geokód, poloha na profilu, agregované hodnocení prodejce,
  refresh endpoint, hybridní fulltext (BM25 + hledání části slova),
  idempotentní rezervace, chytrý formulář prodeje (připomínka Google Lens,
  náhled před publikací, autosave konceptu, duplikace inzerátu, paste/drag-drop
  fotek), mapa polohy, lightbox galerie, sdílení,
  „naposledy zobrazené“ inzeráty a mobilní hamburger menu.
- **Migrace na požadované technologie:** web z JavaScriptu na TypeScript
  (`strict`, typový odraz API v `src/types.ts`), Android z Javy na Kotlin.
- **Testy:** viz kapitola [Testování](#5-testování) (aktuální počty);
  původní přehled uváděl 85 + 61 testů backendu a pokrytí 74,8 % — jde
  o čísla z doby před envelope šifrováním (V11), proto je tato kapitola
  neuvádí jako aktuální.

Demo účty zmiňované v původních podkladech jsou data konkrétní lokální
databáze (nejsou součástí repozitáře ani seed migrací) a jejich hesla se
zde úmyslně neuvádějí — viz [TODO.md](TODO.md).