# AGENTS.md — Track My Market

> **Canonical, vendor-agnostic instructions for AI coding agents and human contributors.**
> Read this file before changing anything. If project behavior, commands, APIs, or conventions change, update this file.
>
> Vendor-specific instruction files are deliberately thin pointers to this document:
> `CLAUDE.md`, `GEMINI.md`, `.github/copilot-instructions.md`, `.cursor/rules/agents.mdc`,
> `.windsurf/rules/agents.md`, `.clinerules`, `CONVENTIONS.md`, `.junie/guidelines.md`,
> `.amazonq/rules/agents.md`, `.roo/rules/agents.md`, `.agent/rules/agents.md`.
> **Do not duplicate project instructions into those files** — edit only this `AGENTS.md`.

---

## 1. What this project is

**Track My Market** is a Java 25 real-time market-data engine with a browser trading desk. It streams live quotes over Real Logic Aeron IPC using zero-allocation SBE v1 encoding, bridges them to Server-Sent Events (SSE), and adds charts, FX/timezone conversion, rule-based alerts with Telegram delivery, portfolio P&L tracking, and a capital-gains tax visualizer.

- **Runtime:** Java 25 (`Thread.ofVirtual()`, records, text blocks)
- **Build:** Gradle 9.9.3 (wrapper), application plugin, SBE stub generation
- **Transport:** Aeron IPC, stream id `1001`, SBE schema `src/main/resources/market-data-schema.xml`
- **Web:** embedded `com.sun.net.httpserver.HttpServer` + virtual threads + SSE
- **Data source:** public Yahoo Finance adapter (no API keys, no KYC)
- **Persistence:** AES-256-GCM encrypted local store (`data/market-store.enc`) or optional PostgreSQL (`HikariCP`) for watchlist & portfolio; JSON (`data/alerts.json`) for alerts; atomic file replacement; all runtime data under `data/` (gitignored)
- **Frontend:** two self-contained HTML pages with inline CSS/JS (no Node build step)
- **Tests:** JUnit 5 + AssertJ + Mockito

Live showcase: <https://abhishekraha.github.io/track-my-market/>

---

## 2. Non-negotiable rules

1. **Java 25 only.** Do not downgrade language features or the toolchain.
2. **No external JSON libraries.** Serialization/parsing is hand-rolled (`AlertJsonCodec`, `PortfolioJsonCodec`, `MarketStoreJsonCodec`, `TaxController`, `PortfolioController.parseBody`). Reuse those helpers instead of adding Jackson/Gson.
3. **Zero-allocation hot path.** Never allocate inside Aeron `onFragment` handlers or `publishTick`. Reuse flyweight encoders/decoders (`wrap(buffer, offset)`); keep prices as scaled `long` and timestamps as `long` nanoseconds.
4. **No blocking I/O on the Aeron poll thread.** HTTP calls, file writes, and SSE fan-out belong on virtual threads or dedicated executors.
5. **Interface-driven design.** Depend on `MarketEventBus`, `MarketDataProvider`, `TaxCalculator`, etc., not concrete implementations, so components remain mockable.
6. **Validate at the boundary.** Controllers throw `IllegalArgumentException` with actionable messages; `MarketHttpServer` maps those to HTTP `400` `{"error":"..."}`.
7. **Tests are the definition of done.** Run the full suite before declaring work complete (see §13).
8. **Keep the two frontend pages and the backend in sync.** Exchange-suffix maps and API field names are duplicated in Java and JavaScript.
9. **No secrets in the repo.** Telegram credentials come from env vars or the persisted alert config (tokens are masked in API responses). PostgreSQL credentials are encrypted at rest in `data/postgres-creds.enc` (AES-256-GCM) or read from `MARKET_POSTGRES_*` env vars, and passwords are always masked (`********`) in API responses and `toString()`.
10. **Update documentation with behavior.** Any API, command, page, or domain-rule change requires updating this file plus the relevant README/roadmap section.

---

## 3. Repository map

```
track-my-market/
├── AGENTS.md                     # THIS FILE — single source of truth for agents
├── README.md                     # User-facing overview, quickstart, API table
├── build.gradle.kts              # Java 25 toolchain, SBE generation, test config
├── docker-compose.yml            # app (:8080) + nginx (:8082), shm_size 512m
├── Dockerfile                    # gradle:9.9.3-jdk25 build -> eclipse-temurin:25-jre
├── nginx/nginx.conf              # gzip + unbuffered SSE reverse proxy
├── docs/
│   ├── AGENTS.md                 # Pointer to this file (kept for docs links)
│   ├── ROADMAP.md                # Phase status and engineering backlog
│   ├── index.html                # Standalone GitHub Pages marketing/showcase page
│   └── superpowers/              # Local plans/specs (gitignored, may not exist in clones)
└── src/
    ├── main/
    │   ├── java/market/
    │   │   ├── MarketApp.java              # Entrypoint; wires repos, engines, HTTP server
    │   │   ├── alert/                      # Alert rules, edge engine, Telegram, JSON codec
    │   │   ├── bus/                        # MarketEventBus + Aeron implementation/telemetry
    │   │   ├── consumer/                   # SBE display consumer and latency stats
    │   │   ├── portfolio/                  # HoldingLot, repository, controller, JSON codec
    │   │   │   └── tax/                    # Modular per-country capital-gains engine
    │   │   ├── producer/                   # Quote -> SBE encoder -> Aeron publisher
    │   │   ├── provider/                   # MarketDataProvider + Yahoo Finance adapter
    │   │   ├── storage/                    # StorageManager, backends, Postgres migration, REST controller
    │   │   │   └── crypto/                 # AesGcmCipher (TMM1 envelope) & MachineKeyStore
    │   │   └── web/                        # HttpServer, SSE broadcaster, watchlist controller & repository
    │   └── resources/
    │       ├── market-data-schema.xml      # SBE v1 MarketTick schema
    │       └── web/
    │           ├── index.html              # Trading desk (quotes, charts, alerts)
    │           └── portfolio.html          # Portfolio P&L + tax desk page
    └── test/java/market/                   # Mirrors main packages; JUnit 5 + AssertJ
```

Persistence files (gitignored, created at runtime):

- `data/alerts.json` — alert rules, history (max 50 events, newest first), Telegram config
- `data/market-store.enc` — AES-256-GCM encrypted watchlist & portfolio holding lots snapshot (`LOCAL_ENCRYPTED` mode)
- `data/postgres-creds.enc` — AES-256-GCM encrypted PostgreSQL connection credentials
- `data/storage-mode.json` — persisted active storage mode (`LOCAL_ENCRYPTED` or `POSTGRES`) and `lastMigrationEpochMs`
- `data/.master.key` — auto-generated 256-bit machine master key with owner-only permissions (unused when `MARKET_STORAGE_KEY` / `-Dmarket.storage.key` passphrase mode is active)
- `data/portfolio.json` — legacy plaintext portfolio lots file (auto-imported into `data/market-store.enc` on first local-encrypted boot if `market-store.enc` does not exist; preserved as a backup)

---

## 4. Build, run, and verify

### Prerequisites

- Java 25 (`java -version` must report 25)
- Network access on first build (Gradle distribution + Maven Central), unless caches are warm

### Commands

```bash
# Compile + run all tests (also regenerates SBE stubs)
./gradlew test

# Run the web desk
./gradlew run --args="--enable-ui"

# Build the installable distribution used by Docker
./gradlew installDist

# Full container stack (app :8080, nginx :8082)
docker compose up -d --build

# Validate compose changes
docker compose config
```

### Offline / wrapper troubleshooting

`gradle/wrapper/gradle-wrapper.properties` pins Gradle `9.9.3`. If the wrapper cannot download it (corporate proxy/offline), use an installed Gradle 9.x or a cached distribution, for example:

```bash
# Windows PowerShell (path varies by machine)
& "$env:USERPROFILE\.gradle\wrapper\dists\gradle-9.8.2-bin\*\gradle-9.8.2\bin\gradle.bat" --no-daemon --offline test
```

Always report when you had to work around the wrapper — do not silently claim `./gradlew test` passed if it did not run.

### Test baseline

At the time of writing the suite has **170 tests in 30 suites**, all green. That number is a baseline, not a target: add tests for new behavior and never reduce coverage.

---

## 5. Architecture and runtime wiring

```
YahooFinanceProvider
        │ RawMarketQuote (poll thread / virtual thread)
        ▼
MarketDataProducer ──SBE encode──▶ Aeron Publication (aeron:ipc?stream-id=1001)
                                        │
                     ┌──────────────────┴──────────────────┐
                     ▼                                     ▼
          MarketDisplayConsumer                  MarketStreamBroadcaster
          (console latency stats)                (decode -> SSE JSON /api/stream)
                                                         │
                                                         ▼
                                             Browser (index.html / portfolio.html)
                                                         │
                                            REST + SSE   ▼
                                             MarketHttpServer
                                        (virtual threads, context path aware)
```

Startup order in `MarketApp`:

1. Parse CLI/env config (`--enable-ui`, symbols, poll interval, port, bind host, context path).
2. Create `AeronEventBus` / media driver, provider, producer.
3. Create `AlertRepository` + `AlertRuleEngine` + `TelegramDispatcher`.
4. Create `StorageManager` (resolves `LOCAL_ENCRYPTED` vs `POSTGRES` backend), `WatchlistRepository` (backed by `storageManager.activeBackend()`), and `PortfolioRepository` (backed by `storageManager.activeBackend()`, auto-subscribes held symbols), then attach both repositories to `StorageManager` for live backend swapping.
5. Create `PortfolioController` and `StorageController`; `MarketHttpServer` creates `TaxController` from the portfolio repository.
6. Start broadcasting, ingestion, and (optionally) the HTTP server.
7. On shutdown, close repositories/storage manager/providers deterministically.

`MarketHttpServer` registers these contexts (all prefixed by the configured context path, default `/`):

`/api/stream`, `/api/symbols`, `/api/search`, `/api/chart`, `/api/fx`, `/api/aeron/stats`, `/api/alerts`, `/api/portfolio`, `/api/storage`, then a catch-all static handler for `/`, `/index.html`, `/portfolio`, `/portfolio/`, `/portfolio.html`.

---

## 6. HTTP surface

All success responses include `{"success":true,...}` unless noted. Validation failures return `400` with `{"error":"..."}`. Unknown paths return `404`; unsupported methods return `405`.

| Page / endpoint | Method | Notes |
| :--- | :--- | :--- |
| `/`, `/index.html` | GET | Trading desk page (`web/index.html`) |
| `/portfolio`, `/portfolio/`, `/portfolio.html` | GET | Portfolio & tax desk (`web/portfolio.html`) |
| `/api/stream` | GET | SSE; initial snapshot then live ticks |
| `/api/symbols` | GET / POST / DELETE | Watchlist list / add / remove |
| `/api/search?q=` | GET | Yahoo symbol search (NSE/BSE/US/global) |
| `/api/chart?symbol=&timeframe=` | GET | Historical candles / intraday points |
| `/api/fx` | GET | FX rates against USD base |
| `/api/aeron/stats` | GET | Telemetry snapshot JSON |
| `/api/alerts` | GET, POST | GET list; POST `/create`, `/update`, `/toggle`, `/delete` |
| `/api/alerts/telegram/config` | GET / POST | Masked Telegram config |
| `/api/alerts/telegram/test` | POST | Send a test message |
| `/api/portfolio` | GET | `{"lots":[...]}` |
| `/api/portfolio/lots/create` | POST | `{symbol, buyPrice, buyDate?, quantity?, notes?}` |
| `/api/portfolio/lots/update` | POST | `{id, symbol?, buyPrice?, buyDate?, quantity?, notes?}` |
| `/api/portfolio/lots/delete` | POST / DELETE | `{id}` |
| `/api/portfolio/tax/countries` | GET | Registered domiciles + supported flag + metadata |
| `/api/portfolio/tax/estimate` | POST | Simulated sell estimate (see §9) |
| `/api/storage/status` | GET | Active backend mode, watchlist/lot counts, masked PostgreSQL config, `lastMigrationEpochMs` |
| `/api/storage/postgres/test` | POST | Test PostgreSQL connectivity using request or saved/env credentials |
| `/api/storage/postgres/config` | POST | Validate and save encrypted PostgreSQL credentials (`data/postgres-creds.enc`), returning masked config |
| `/api/storage/migrate` | POST | Migrate local watchlist & lots to PostgreSQL (`strategy`: `MERGE` or `REPLACE`) and live-swap backend |

Notes:

- All frontend fetches use the page-derived `APP_BASE`, never hard-coded `/api/...`, so reverse-proxy context paths work.
- Portfolio endpoints accept `POST` and `DELETE` where noted; keep both when adding clients.
- `TaxController` is constructed inside `MarketHttpServer` (`portfolioController.getRepository()`), so new tax routes belong in the `/api/portfolio` dispatcher.

---

## 7. Frontend

There is **no frontend build step**. Both pages are standalone HTML with inline `<style>` and `<script>`.

- **`src/main/resources/web/index.html`** — trading desk: live watchlist, TradingView Lightweight Charts, FX/timezone toggles, telemetry HUD, alerts drawer, header portfolio P&L pill linking to `./portfolio`, and header storage status pill (`#storageStatusBtn`) opening the Database Settings & Migration modal (`<dialog id="storageModal">`).
- **`src/main/resources/web/portfolio.html`** — full-width Open Holdings desk with centred `<dialog>` modals for Add/Edit Holding, "Visualize Sell", and Database Settings & Migration (`#storageStatusBtn` / `<dialog id="storageModal">`); live P&L/day P&L, FX-aware summary, and a country-specific tax estimator (only the tax types that domicile actually has).

Rules:

- Derive the API base exactly like the existing pages:
  `const APP_BASE = window.location.pathname.replace(/\/portfolio(?:\.html)?\/?$/, '')` (portfolio page) or the index-page equivalent.
- Preserve the dark-slate HFT aesthetic and existing CSS tokens/classes; extend rather than re-theme.
- Keep the symbol → currency and symbol → exchange-country maps in JS in sync with `TaxCountryRegistry.inferExchangeCountry`.
- When page content changes, update the relevant assertions in `MarketHttpServerTest` (it checks served HTML contains key element IDs and endpoints).
- Validate syntax before finishing:

```bash
# Extract inline scripts, then check each block
node --check <extracted-script.js>
```

Any non-inline asset added to a page must be served by `MarketHttpServer`; otherwise it will 404 under the catch-all static handler.

---

## 8. Portfolio domain

`HoldingLot` fields: `id`, `symbol`, `quantity`, `buyPrice`, `buyDate` (`YYYY-MM-DD`), `notes`, `createdAtEpochMs`, `updatedAtEpochMs`.

Behavior and constraints:

- `quantity` defaults to `1.0` when omitted; must be finite and positive.
- `buyPrice` must be finite and positive (native exchange currency).
- Symbols are uppercased, trimmed, and must match `^[A-Z0-9_.-]+$`.
- Dates must parse as ISO `YYYY-MM-DD`; invalid dates are rejected.
- Lots are persisted via `PortfolioRepo-Persistence` virtual-thread executor using the active `MarketStorageBackend` (`EncryptedFileStorageBackend` with atomic temp-file + `ATOMIC_MOVE` replacement on `data/market-store.enc`, or `PostgresStorageBackend` on `<schema>.holding_lots`). A standalone `Path` constructor remains for legacy/unit-test usage.
- `WatchlistRepository` (`market.web`) persists watchlist symbols to the active `MarketStorageBackend` (seeding `MARKET_SYMBOLS` only when persisted watchlist is empty), normalizes symbols, syncs `MarketDataProvider` subscriptions, and supports `swapBackend` during live migration.
- Held symbols are auto-subscribed to `MarketDataProvider` on load/create.
- **There is intentionally no sell/realized-trade flow.** The "Visualize Sell" feature is a *simulation* only: it must never mutate lots, create trades, or persist state.
- Live metrics: unrealized P&L = `(livePrice - buyPrice) * quantity`; day P&L uses `previousClose`; values are computed natively per symbol and converted with `/api/fx` only for aggregated display.
- If a symbol has no live tick yet, its current value/day P&L show `--` and are excluded from live aggregation; invested capital still counts.

---

## 9. Capital-gains tax engine

### 9.1 Module contract

Package: `market.portfolio.tax`

- `TaxCalculator` — per-country plugin: `countryInfo()` + `estimate(TaxEstimateRequest)`.
- `TaxCalculationSupport` — shared FIFO allocation, holding-period split, loss offsets, exemptions, cess, per-lot breakdown, net payouts, net profit, and holding-period projection. Country classes supply two `CountryRuleConfig`s: **domestic** and **foreign**; each config also declares how the result should be presented (`splitByHoldingPeriod`, `longTermReliefAvailable`, `taxApplies`, `taxRegimeLabel`, `primaryTaxLabel`, `longTermTaxLabel`, `projectionLabel`).
- `TaxCountryRegistry` — thread-safe registry; `listCountries()` feeds the UI dropdown; `requireCalculator(code)` resolves `IN`, `US`, `AE`, `RU`.
- `TaxController` — `GET /api/portfolio/tax/countries`, `POST /api/portfolio/tax/estimate`.
- Result records: `TaxEstimateResult` (aggregate) and `LotTaxBreakdown` (per lot).

Request payload for `POST /api/portfolio/tax/estimate`:

```json
{
  "countryCode": "IN",
  "symbol": "TCS.NS",
  "lotId": "optional-single-lot-id",
  "sellPrice": 4100.0,
  "sellDate": "2026-12-09",
  "quantity": 5.0,
  "applyExemption": true,
  "includeCess": true
}
```

If `lotId` is omitted, all lots for `symbol` are evaluated (FIFO). If `lotId` is supplied, `symbol` is optional but must match when provided.

### 9.2 Calculation semantics

- Lots are sorted FIFO by `buyDate`, then `createdAtEpochMs`, then `id`.
- Long-term when `sellDate.isAfter(buyDate.plusMonths(thresholdMonths))`; the eligible date reported to the UI is `buyDate.plusMonths(thresholdMonths).plusDays(1)`.
- `holdingDays = ChronoUnit.DAYS.between(buyDate, sellDate)`.
- Loss offsets are config-driven (`shortTermLossOffsetsLongTerm`, `longTermLossOffsetsShortTerm`).
- Annual LTCG exemption is applied only when `applyExemption` is true, the exemption is non-zero, and the gain is positive.
- Cess is applied when `includeCess` is true.
- Per-lot tax is allocated proportionally across positive gains in the same term bucket.
- Outputs include `shortTermNetPayout`, `longTermNetPayout`, `netProceedsAfterTax`, matching net-profit fields (`shortTermNetProfit`, `longTermNetProfit`, `netProfitAfterTax`), and a projection for waiting until the long-term relief: `projectedLtcgEligibleDate`, `projectedLtcgDaysRemaining`, `projectedLtcgTotalTax`, `projectedLtcgNetPayout`, `projectedLtcgTaxSavings`, `projectedLtcgNetProfit`.
- Presentation is country-specific: `splitByHoldingPeriod` false (UAE 0%, Russia foreign NDFL) renders a single aggregate tax bucket; `longTermReliefAvailable` false hides the holding-period projection; `taxApplies` false marks a genuinely zero-tax estimate. The UI uses `primaryTaxLabel`, `longTermTaxLabel`, `projectionLabel`, and `taxRegimeLabel` instead of hard-coded STCG/LTCG wording, so Russia shows NDFL + the 3-year holding exemption rather than Indian tax types.
- `foreignAsset` is `true` when the inferred exchange country differs from the selected domicile (unrecognized exchanges count as foreign). Foreign rules also emit a domicile warning.

### 9.3 Country rule matrix

Rates are deliberately simple **estimates**, not tax advice.

| Domicile | Asset class | LTCG threshold | STCG | LTCG | Exemption | Loss offsets | Cess |
| :--- | :--- | :---: | :--- | :--- | :--- | :--- | :---: |
| **IN** | Domestic listed (`.NS/.BO/.IN`) | 12 months | 20% | 12.5% | ₹1,25,000 | STCL → LTCG only | 4% |
| **IN** | Foreign | 24 months | 30% slab estimate | 12.5% | none | STCL → LTCG only | 4% |
| **US** | Worldwide | 12 months | 24% ordinary estimate | 15% | none | Both directions | none |
| **AE** (Dubai/UAE) | Worldwide | 12 months | 0% | 0% | none | n/a | none |
| **RU** | Domestic / EAEU (`.ME`) | 36 months | 13% NDFL | 0% | none | Both directions | none |
| **RU** | Foreign | 36 months | 13% NDFL | 13% NDFL (no Art. 219.1 0%) | none | Both directions | none |

Known simplifications: no state/NIIT (US), no DTAA/foreign-tax-credit calculation, no indexation, no FX-adjusted cost basis, no surcharge/progressive slabs beyond the stated flat estimates. Keep UI disclaimers honest when editing rates.

### 9.4 Adding a country

1. Implement `XxxTaxCalculator implements TaxCalculator` using `TaxCalculationSupport.calculate(request, DOMESTIC_CONFIG, FOREIGN_CONFIG)`.
2. Register it in `TaxCountryRegistry`'s constructor.
3. Extend `TaxCountryRegistry.inferExchangeCountry` **and** `getExpectedExchangeCountryCode` in `portfolio.html` with the new exchange suffixes.
4. Add tests: at minimum a calculator unit test plus registry/HTTP assertions if behavior changes.
5. Update the matrix in this file and the supported-domicile list in `README.md`.

### 9.5 Exchange inference

Suffix mapping lives in `TaxCountryRegistry.inferExchangeCountry` (mirrored in JS): `.NS/.BO/.IN` → IN, `.L/.LON` → GB, `.TO/.V` → CA, `.T` → JP, `.SS/.SZ` → CN, `.SA` → BR, `.DE/.F` → DE, `.PA` → FR, `.HK` → HK, `.AX` → AU, `.SW` → CH, `.KS/.KQ` → KR, `.ME` → RU, `.DU/.AD/.AE` → AE, `.US/.A/.B` → US; a bare ticker without `.` or `-` is treated as US. Keep the Java and JS copies identical.

---

## 10. Alerting domain

- Conditions: `ABOVE`, `BELOW` (strict/non-strict threshold behavior is covered by `AlertRuleEngineTest`).
- Modes: `ONE_SHOT` (transitions to `TRIGGERED`) and `RECURRING` (cooldown-clamped).
- Statuses: `ACTIVE`, `TRIGGERED`, `DISABLED`.
- History keeps the newest 50 events.
- Telegram config can be persisted through the API (masked) or supplied via `TELEGRAM_BOT_TOKEN` / `TELEGRAM_CHAT_ID`.
- The desk UI exposes an alerts drawer and chart-click prefill; keep DOM IDs used by `MarketHttpServerTest` stable.

---

## 11. Durable storage & PostgreSQL migration

Packages: `market.storage` and `market.storage.crypto`.

### 11.1 Storage backends & encryption

- **`MarketStorageBackend`** — storage abstraction for watchlist symbols and holding lots implemented by:
  - `EncryptedFileStorageBackend` (`StorageMode.LOCAL_ENCRYPTED`): stores `{watchlist, lots}` (`MarketStoreJsonCodec`) encrypted in `data/market-store.enc` via atomic temp-file + `ATOMIC_MOVE` replacement. Auto-imports `data/portfolio.json` on first boot if `market-store.enc` does not exist, leaving `data/portfolio.json` intact.
  - `PostgresStorageBackend` (`StorageMode.POSTGRES`): backed by HikariCP (`tmm-postgres`, max pool size 5, 5s connection timeout). Validates schema names (`^[a-zA-Z_][a-zA-Z0-9_]*$`), creates non-`public` schemas if missing, and initializes `<schema>.watchlist_symbols`, `<schema>.holding_lots`, and `idx_holding_lots_symbol`.
- **`AesGcmCipher`** — authenticated AES-256-GCM envelope format `[4B "TMM1"][1B version=1][16B salt][12B IV][ciphertext + 16B GCM tag]` with AAD over the 33-byte header.
- **`MachineKeyStore`** — resolves the 256-bit AES key:
  - If `MARKET_STORAGE_KEY` env var or `-Dmarket.storage.key` system property is set, derives a key per envelope using PBKDF2-HMAC-SHA256 (310,000 iterations).
  - Otherwise, loads or auto-generates a 32-byte random key in `data/.master.key` with owner-only POSIX/ACL permissions.
- **`EncryptedCredentialsStore`** — stores `PostgresCredentials` encrypted in `data/postgres-creds.enc`. Falls back to `MARKET_POSTGRES_*` environment variables when `data/postgres-creds.enc` is absent and `MARKET_POSTGRES_HOST` is non-blank. Passwords are always masked (`********`) in API JSON and `toString()`.

### 11.2 Configuration variables

| Variable | System property | Default | Purpose |
| :--- | :--- | :--- | :--- |
| `MARKET_STORAGE_MODE` | `market.storage.mode` | `LOCAL_ENCRYPTED` (or persisted `data/storage-mode.json`) | Active backend (`LOCAL_ENCRYPTED` or `POSTGRES`). Overrides `storage-mode.json` when explicitly set. |
| `MARKET_STORAGE_KEY` | `market.storage.key` | empty (uses `data/.master.key`) | Passphrase for PBKDF2-HMAC-SHA256 encryption key derivation. |
| `MARKET_POSTGRES_HOST` | — | empty | PostgreSQL host (env fallback when `data/postgres-creds.enc` is absent). |
| `MARKET_POSTGRES_PORT` | — | `5432` | PostgreSQL port (`1`–`65535`). |
| `MARKET_POSTGRES_DB` | — | empty | PostgreSQL database name. |
| `MARKET_POSTGRES_USER` | — | empty | PostgreSQL username. |
| `MARKET_POSTGRES_PASSWORD` | — | empty | PostgreSQL password. |
| `MARKET_POSTGRES_SSL_MODE` | — | `prefer` | PostgreSQL SSL mode (`disable`, `allow`, `prefer`, `require`, `verify-ca`, `verify-full`). |
| `MARKET_POSTGRES_SCHEMA` | — | `public` | Target PostgreSQL schema for tables. |

### 11.3 Local-to-PostgreSQL migration

`StorageManager.migrateLocalToPostgres(creds, strategy)` (invoked via `POST /api/storage/migrate` or the UI `#storageModal` opened from `#storageStatusBtn`):

1. Flushes any pending async `PortfolioRepository` writes (`persistNow()`).
2. Reads the local watchlist and lots from `EncryptedFileStorageBackend` (`data/market-store.enc` remains untouched as a local backup).
3. Connects to PostgreSQL (`testConnection()`) and applies `MigrationStrategy` transactionally via `replaceAll`:
   - `MERGE` (default): unions remote and local watchlist symbols (preserving order) and merges lots by `id` (local overrides matching `id`s).
   - `REPLACE`: overwrites remote `watchlist_symbols` and `holding_lots` with the local snapshot.
4. Saves encrypted credentials to `data/postgres-creds.enc` and writes `data/storage-mode.json` (`mode: POSTGRES`, `lastMigrationEpochMs`).
5. Live-swaps `WatchlistRepository` and `PortfolioRepository` to the PostgreSQL backend without restarting the server.

---

## 12. Coding conventions

- **Models:** Java `record`s with compact constructors for defensive copies/null normalization.
- **JSON:** build with `StringBuilder` + `escapeJson`; parse with `PortfolioController.parseBody` / `AlertJsonCodec`. Never interpolate unescaped user input.
- **Errors:** throw `IllegalArgumentException` with user-actionable text; do not leak stack traces to HTTP clients.
- **Concurrency:** repositories use `ConcurrentHashMap`/`synchronized` and immutable snapshots; persistence writes are versioned and atomic.
- **Time:** ISO `LocalDate` at boundaries; epoch millis for creation timestamps; nanoseconds on the bus.
- **Money:** native currency until display; never round persisted values (fractional precision is tested).
- **Naming:** packages under `market.*`; tests mirror production packages and use `@DisplayName` sentences.
- **Commits:** conventional style, e.g. `feat(portfolio): ...`, `fix(portfolio): ...`, `docs: ...`. Keep unrelated refactors out of feature commits.

---

## 13. Verification and definition of done

Before saying a task is complete:

```bash
./gradlew test                  # must be green
docker compose config           # only when Docker files changed
node --check <inline scripts>   # only when HTML/JS changed
```

Also:

- Add/update tests for every behavior change (unit + HTTP integration when routes change).
- Verify both the root context (`/`) and a non-root context (e.g. `MARKET_SERVER_CONTEXT_PATH=/market`) for routing changes.
- Do not claim a test run happened if it failed to start (for example, a Gradle download timeout). Report the workaround.
- For UI changes, at minimum syntax-check the scripts and confirm the served HTML contains the expected IDs/endpoints; a live browser smoke test is preferred.

---

## 14. Documentation map and update rules

| Document | Purpose | When to update |
| :--- | :--- | :--- |
| `AGENTS.md` (root) | Canonical agent/contributor guide | Any behavior, command, API, or convention change |
| `README.md` | Public overview, quickstart, API table | User-visible features/endpoints/config |
| `docs/ROADMAP.md` | Phase status and backlog | Phase delivered or scope changes |
| `docs/index.html` | Standalone GitHub Pages showcase (real screenshots live in `docs/assets/`) | Marketing/preview changes (manual sync) |
| `docs/AGENTS.md` | Pointer only | Never add content here |
| Vendor pointer files | Pointer only | Never add content here |

`docs/superpowers/` and `data/` are gitignored; local plans/specs there are not part of the published repo.

---

## 15. Known gotchas

- **Gradle wrapper + network:** the wrapper needs `gradle-9.9.3`; offline machines may fail to download it. Use a cached 9.8.x/9.9.x distribution and `--offline` if dependencies are cached, and say so.
- **Context path:** all frontend calls derive `APP_BASE`; tests cover `/market` as well as `/`. Do not hard-code `/api`.
- **Line endings:** Git may warn about LF→CRLF conversion on Java files; preserve the file's existing style.
- **Static resources:** only `index.html` and `portfolio.html` are served as pages; other files under `web/` would need explicit routing.
- **Persistence:** `data/` is gitignored and created at runtime; never commit user data or tokens.
- **`docs/index.html`** is a standalone showcase and is **not** served by the Java app; changes there do not affect the desk.
- **Date boundaries:** the long-term boundary is strict (`isAfter`) and the eligible date is `+1 day`; do not "simplify" this without updating tests.

---

## 16. Multi-agent engineering roster

The project was built with a specialized multi-agent workflow. Roles remain useful as review lenses:

```mermaid
graph TD
    subgraph Ingestion["Ingestion Layer"]
        A[Ingestion Provider Agent] -->|RawMarketQuote| B[Producer Engine]
    end
    subgraph Bus["Ultra-Low Latency Bus"]
        B -->|UnsafeBuffer| C[Aeron Bus & SBE Engineer Agent]
        C -->|SBE v1 MarketTick| D[Embedded Aeron IPC Stream 1001]
    end
    subgraph Consumers["Consumers & Broadcasting"]
        D -->|FragmentHandler| E[MarketDisplayConsumer]
        D -->|FragmentHandler| F[Broadcaster & Web Server Engineer Agent]
    end
    subgraph Presentation["Client & Visualization"]
        F -->|SSE /api/stream| G[UI Implementer Agent]
        G -->|REST /api/*| F
    end
    subgraph Domain["Domain Features"]
        G --> P[Portfolio & Tax Engineer Agent]
        P --> C
    end
    subgraph Docs["Documentation & Developer Experience"]
        H[Technical Marketing & Docs Engineer] --> G
        H --> P
    end
```

- **Ingestion Provider Agent** — `YahooFinanceProvider`, `MarketDataProvider`, `RawMarketQuote`; Yahoo cookie (`A3`)/crumb negotiation, per-symbol deduplication, multi-exchange search (NSE/BSE/global), and delisted-ticker aliases.
- **Aeron Bus & SBE Engineer Agent** — `market-data-schema.xml`, `AeronEventBus`, generated `market.sbe.*` stubs; 64-byte `MarketTick` (scaled `uint64` prices, `int64` epoch nanos, fixed-width symbol/ISIN/SEDOL/RIC), off-heap `UnsafeBuffer`, embedded `ArchivingMediaDriver`, lock-free polling.
- **Broadcaster & Web Server Engineer Agent** — `MarketStreamBroadcaster`, `MarketHttpServer`, `DynamicWatchlistController`; Aeron → SSE fan-out, initial quote snapshot for new clients, virtual-thread HTTP, runtime symbol management.
- **UI Implementer Agent** — `index.html`; dark-slate HFT theme, TradingView Lightweight Charts, latency HUD, debounced search, price flashes, alerts drawer, portfolio header pill.
- **Portfolio & Tax Engineer Agent** — `market.portfolio`, `market.portfolio.tax`, `portfolio.html`; holdings CRUD, FX-aware P&L, FIFO simulator, per-country rules, `/api/portfolio/*`, LTCG projections.
- **Technical Marketing & Docs Engineer Agent** — `docs/index.html`, `README.md`, `docs/ROADMAP.md`, and this canonical guide.

---

## 17. Handoff contracts

| Producer | Consumer | Contract |
| :--- | :--- | :--- |
| Ingestion provider | Producer / Aeron | `RawMarketQuote` with epoch-nanosecond timestamps |
| Aeron/SBE engineer | Broadcaster / consumer | SBE `MarketTick` on `aeron:ipc?stream-id=1001` |
| Broadcaster | UI | SSE `/api/stream` JSON snapshots and ticks |
| Portfolio repository | Controller / tax engine | Immutable `HoldingLot` snapshots, serialized mutations |
| Tax calculators | `TaxController` / UI | `TaxEstimateResult` + `LotTaxBreakdown` JSON |
| Docs agent | Users / agents | README quickstart, roadmap, this canonical guide |
