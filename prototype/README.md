# 10 Billion Accounts — Local Backend Prototype

This directory contains a small working **Java 21 / Spring Boot / Google Spanner Emulator** backend prototype demonstrating the **correctness** of the architecture described in:

- [../README.md](../README.md)
- [../design-document.md](../design-document.md)
- [../architecture-decisions.md](../architecture-decisions.md)

> **Important Scope Disclaimer:**
> This local prototype demonstrates API contracts, normalization rules, atomic transaction structure, idempotency semantics, and uniqueness under local concurrency.
> It **does NOT prove production latency, throughput, multi-zone fault tolerance, or performance at 10 billion accounts.**
> Redis and Bloom filters are intentionally omitted from this correctness-first baseline.

---

## Project Structure

```text
prototype/
├── src/main/java/com/omkar/accounts/
│   ├── AccountsApplication.java
│   ├── config/        # Spanner client, emulator schema initializer, rate limit filter
│   ├── controller/    # Availability, Registration, and TEST-ONLY dev session endpoints
│   ├── dto/           # Request/response Java records
│   ├── exception/     # Custom API exceptions + GlobalExceptionHandler (200/201/400/401/409/429/503)
│   ├── repository/    # AccountStore interface + SpannerAccountRepository
│   ├── service/       # AvailabilityService, RegistrationService, SignupSessionService
│   └── util/          # IdentifierNormalizer, PayloadHasher, UuidBytesUtil, TokenBucketRateLimiter
├── src/main/resources/application.yml
├── src/test/java/     # Unit, MockMvc, DDL loader, InMemory double, and Spanner Emulator integration tests
├── pom.xml
├── docker-compose.yml
├── schema.sql         # Single source of truth for Spanner GoogleSQL DDL
├── postman-collection.json
├── .gitignore
└── README.md
```

---

## Key Concepts (Plain-English Summary)

1. **Why not `SELECT` then `INSERT`?**
   If two users check `"alice"` at the exact same moment, both see `AVAILABLE`, and both try to insert. Only a database-enforced **unique primary key inside an atomic transaction** stops both from winning.
2. **Why one Spanner transaction?**
   Every registration writes **4 rows together** (`Accounts`, username in `IdentifierRegistry`, email in `IdentifierRegistry`, and `RegistrationRequests` receipt). If the email is already taken, the entire transaction rolls back — no orphan account or leaked username claim is left behind.
3. **Why `bucket = MOD(MOD(FARM_FINGERPRINT(canonical_key), 1024) + 1024, 1024)`?**
   Alphabetical keys like `alice`, `alice2`, `alice3` can land near each other in an ordered database. Prefixing with a deterministic hash bucket spreads distinct keys evenly across Spanner splits while keeping the full `canonical_key` in the primary key so collisions can never cause false duplicates.
4. **Why generate `accountId` outside the retry loop?**
   Spanner retries aborted transactions automatically. Generating the random UUID once before entering the retry callback ensures retries attempt to commit the same logical account ID.
5. **Why `Idempotency-Key`?**
   If the network drops after the server commits an account, the client retries with the same `Idempotency-Key` and payload. The server finds the committed receipt in `RegistrationRequests` and returns `200 OK` with the original `accountId` instead of failing with `409 Conflict`. Reusing the same key with a different payload is rejected with `409`.
6. **Why does the Spanner Emulator behave differently under concurrency?**
   Google's local Spanner Emulator only executes **one read-write transaction at a time** (unlike production Spanner's fine-grained row locking). Heavy concurrency causes retries (`ABORTED`) and slower throughput locally, which is why our repository retries `ABORTED` within a bounded deadline and returns `503` if still unresolved.

---

## Normalization Policy (v1)

- **Username:** Trim whitespace, allow ASCII `[A-Za-z0-9_]` only, length 3–30, lowercase using `Locale.ROOT`. Canonical key: `u:<normalized>`.
- **Email:** Trim whitespace, bounded ASCII subset, max 254 chars, lowercase **domain** only, **preserve local-part case**, no dot stripping and no `+tag` stripping. Canonical key: `e:<local>@<lowerDomain>`.
- **Idempotency-Key:** Trim whitespace, ASCII `[A-Za-z0-9._:-]`, length 8–128.

---

## Test-Only Email Verification Mechanism

Exact email availability checks must never be open to unauthenticated callers (to prevent email enumeration).

In production, an external signup flow verifies mailbox ownership (OTP / magic link) and issues a signed token. For local testing, this prototype provides a **TEST-ONLY** helper endpoint (controlled by `app.auth.dev-token-enabled=true`):

```http
POST http://localhost:8080/api/v1/dev/signup-session
Content-Type: application/json

{"email": "alice@example.com"}
```

It returns a short-lived HMAC-SHA256 signed Bearer token bound strictly to that canonical email address. If `APP_DEV_SESSION_SECRET` is not set, a fresh random key is generated in memory at startup (no hardcoded secret is stored in the repository).

> Disabled by default (`app.auth.dev-token-enabled=false`). Enable explicitly only in local demo mode (`--spring.profiles.active=local-demo` or `APP_DEV_TOKEN_ENABLED=true`). `DevSessionController` also rejects non-loopback callers and any proxied request carrying `X-Forwarded-For`, `Forwarded`, or `X-Real-IP` with `403 Forbidden`. Never enable in production.

---

## API Endpoints

| Endpoint | Headers | Success | Errors |
|---|---|---|---|
| `POST /api/v1/dev/signup-session` *(TEST-ONLY)* | `Content-Type: application/json` | `200 OK` | `400`, `429` |
| `POST /api/v1/availability/username` | `Content-Type: application/json` | `200 OK` (`AVAILABLE` / `TAKEN`, `reservation: false`) | `400`, `429`, `503` |
| `POST /api/v1/availability/email` | `Authorization: Bearer <token>` | `200 OK` (`AVAILABLE` / `TAKEN`, `reservation: false`) | `400`, `401`, `429`, `503` |
| `POST /api/v1/register` | `Authorization: Bearer <token>`, `Idempotency-Key: <key>` | `201 Created` (new) / `200 OK` (replay) | `400`, `401`, `409`, `429`, `503` |

---

## Windows Setup Instructions (PowerShell)

### Prerequisites

1. **Java 21+** (Java 22 is installed on the test machine and compiles with `--release 21`; set `JAVA_HOME` to your JDK installation directory):
   ```powershell
   $env:JAVA_HOME = "C:\Program Files\Java\jdk-22" # or your JDK 21+ path
   java -version
   ```
2. **Apache Maven 3.9+** (install via `winget install Apache.Maven` and restart PowerShell, or point `$mvn` at an existing Maven binary):
   ```powershell
   mvn -version
   ```
   *(Tip: If your `C:` drive is low on disk space, add `"-Dmaven.repo.local=D:\.m2-repo"` and set `$env:TEMP = "D:\.m2-tmp"; $env:TMP = "D:\.m2-tmp"` before running Maven.)*
3. **Docker Desktop for Windows** (required on Windows to run the official Google Spanner Emulator — Google only ships a native binary for Linux):
   - Free enough disk space on `C:` (Docker Desktop / WSL2 require several GB).
   - Run in an **Administrator** PowerShell:
     ```powershell
     wsl --install
     ```
     Reboot Windows when prompted.
   - Install Docker Desktop:
     ```powershell
     winget install Docker.DockerDesktop
     ```
   - Start Docker Desktop and wait until the engine shows "Running", then verify:
     ```powershell
     docker --version
     docker info
     ```

### 1. Start the Local Google Spanner Emulator

```powershell
cd "d:\SYSTEAM DESIGH PROJECT\prototype"
docker compose up -d
```

Ports exposed locally:
- `localhost:9010` — gRPC endpoint (used by the Java Spanner client)
- `localhost:9020` — REST/HTTP gateway endpoint

### 2. Run the Spring Boot Application

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-22" # or your JDK 21+ path
$env:SPANNER_EMULATOR_HOST = "127.0.0.1:9010"
cd "d:\SYSTEAM DESIGH PROJECT\prototype"
mvn spring-boot:run "-Dspring-boot.run.profiles=local-demo"
```

On first startup against the local loopback Spanner Emulator (`localhost` / `127.0.0.1` / `[::1]` with `app.spanner.auto-init=true`), `SpannerConfig.databaseClient(...)` invokes `SpannerSchemaInitializer.initializeIfLocalEmulator(...)` **before** creating `DatabaseClient` (so `google-cloud-spanner`'s multiplexed session initialization never caches a startup `NOT_FOUND` error). It idempotently checks existence first and only creates missing resources:
- Instance: `test-instance` (`emulator-config`)
- Database: `accounts-db`
- Tables from `schema.sql`: `Accounts`, `IdentifierRegistry`, `RegistrationRequests`

Automatic provisioning is skipped whenever `app.spanner.auto-init=false` or `app.spanner.emulator-host` is blank or non-loopback.

### 3. Test With Postman

Import `prototype/postman-collection.json` into Postman and run requests **1 through 9** in order. Request 1 automatically saves the test-only `authHeader` collection variable for requests 3, 4, 6, 7, and 8.

### 4. Run Automated Tests

**Unit, MockMvc, DDL loader, and in-memory double tests (works without Docker):**

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-22" # or your JDK 21+ path
cd "d:\SYSTEAM DESIGH PROJECT\prototype"
mvn test
```

**Real Google Spanner Emulator integration + 100-thread concurrency test (requires `docker compose up -d`):**

```powershell
$env:JAVA_HOME = "C:\Program Files\Java\jdk-22" # or your JDK 21+ path
$env:SPANNER_EMULATOR_HOST = "localhost:9010"
cd "d:\SYSTEAM DESIGH PROJECT\prototype"
mvn test -Dtest=SpannerEmulatorIntegrationTest
```

*(If `C:` is full on Windows, add `"-Dmaven.repo.local=D:\.m2-repo"` to the `mvn` commands above.)*

### 5. Stop and Clean Up Emulator

```powershell
cd "d:\SYSTEAM DESIGH PROJECT\prototype"
docker compose down
```

---

## Actual Observed Test Results (2026-12-23)

Environment verified on the local Windows machine:
- **Java:** `22.0.2` (`C:\Program Files\Java\jdk-22`, compiled with `--release 21`)
- **Maven:** `3.9.11` (`C:\Users\win10\.m2\wrapper\dists\apache-maven-3.9.11\03d7e36a140982eea48e22c1dcac01d8862b2550b2939e09a0809bbc5182a5bc\bin\mvn.cmd`, offline mode `-o -B -Dmaven.repo.local=D:\.m2-repo`, `java.io.tmpdir=D:\.m2-tmp`)
- **Docker / Spanner Emulator:** Running (`accounts-spanner-emulator`, `gcr.io/cloud-spanner-emulator/emulator:latest`) on `localhost:9010` (gRPC) and `localhost:9020` (REST)
- **Multiplexed sessions:** Kept enabled by default (`Multiplexed sessions enabled: true`, RW enabled)

### Initial Run (Before Initialization-Order Fix)

- **Result:** `41 run, 1 failure, 1 error, 0 skipped` (`BUILD FAILURE`)
- All 39 unit/contract tests passed.
- Both `SpannerEmulatorIntegrationTest` methods failed because `SpannerConfig.databaseClient(...)` called `spanner.getDatabaseClient(databaseId)` before `SpannerSchemaInitializer` (`ApplicationRunner`) created the instance and fresh test database (`accounts_it_60277105`), causing `SessionClient.createMultiplexedSession` to cache `NOT_FOUND` / `InstanceNotFoundException`.

### Executed After Security Hardening (PASSED — Verified From Surefire Reports)

`SpannerSchemaInitializer.initializeIfLocalEmulator(...)` runs inside `SpannerConfig.databaseClient(...)` before `spanner.getDatabaseClient(databaseId)`, is idempotent on restart, and restricts auto-provisioning strictly to `app.spanner.auto-init=true` and validated loopback hosts (`localhost`, `127.0.0.1`, `[::1]`; rejects userinfo, queries, fragments, arbitrary paths, and invalid ports).

| Test Suite | Tests Run | Failures / Errors / Skipped | Time |
|---|---:|---:|---:|
| `SpannerSchemaInitializerTest` (DDL parsing, hardened loopback-only guard, default `dev-token-enabled=false`, disabled/remote skip, idempotent re-init) | 4 | 0 / 0 / 0 | 20.67 s |
| `ApiContractMockMvcTest` (HTTP `200`, `201`, `400`, `401`, `403` non-local/proxied dev auth, `409`, `503`) | 7 | 0 / 0 / 0 | 25.74 s |
| `RateLimiterTest` (token-bucket burst enforcement for `429`) | 1 | 0 / 0 / 0 | 0.014 s |
| `SpannerEmulatorIntegrationTest` (real Google Spanner Emulator on `127.0.0.1:9010`, fresh isolated DB `accounts_it_fdc4fa1f`) | 2 | 0 / 0 / 0 | 139.2 s |
| `RegistrationAndAvailabilityServiceTest` (uses `InMemoryAccountStore` test double, **not** Spanner) | 11 | 0 / 0 / 0 | 0.630 s |
| `IdentifierNormalizerTest` | 20 | 0 / 0 / 0 | 0.723 s |

**Total executed tests:** `45 run, 0 failures, 0 errors, 0 skipped` (`BUILD SUCCESS`, `04:18 min`; all 44 previous tests plus 1 new `ApiContractMockMvcTest` test blocking non-local/proxied requests to `/api/v1/dev/signup-session`).

Observed 100-request concurrency races:
- **Real Google Spanner Emulator (`accounts_it_fdc4fa1f`):** `201=1 409=99 503=0 other=0 | Spanner committed_username_rows=1 total_accounts=2 total_identifiers=4`
- **`InMemoryAccountStore` test double (NOT Spanner):** `succeeded=1 rejected_409=99 failed=0 dbAccounts=1 dbIdentifiers=2 dbReceipts=1`

Database isolation check:
- Fresh emulator container (`accounts-spanner-emulator`) bound strictly to `127.0.0.1:9010` and `127.0.0.1:9020`.
- Instance `test-instance` and isolated database `accounts_it_fdc4fa1f` created with 3 DDL statements before `DatabaseClient` creation.

### Verified PowerShell End-to-End API Tests (Live `accounts-db`, Synthetic `example.com`)

Executed against the running Spring Boot prototype (`http://localhost:8080`) and Spanner Emulator (`localhost:9010`):
- Static assets: `/` (`200`), `/styles.css` (`200`), `/app.js` (`200`)
- Check new username (`ui_smoke_27aab3ec`) → `HTTP 200`, `status=AVAILABLE`, `reservation=false`
- Issue `TEST-ONLY` dev signup session (`ui_smoke_27aab3ec@example.com`) → `HTTP 200`
- Check new email → `HTTP 200`, `status=AVAILABLE`
- Register new account → `HTTP 201`, `status=REGISTERED`, `replayed=false` (`accountId=25889c95-5b96-48eb-ab0b-5a9b1ff35927`)
- Duplicate username (`UI_SMOKE_27AAB3EC` + fresh email) → `HTTP 409`, `code=IDENTIFIER_CONFLICT`
- Duplicate email (fresh username `ui_rb_27aab3ec` + `@EXAMPLE.COM`) → `HTTP 409`, `code=IDENTIFIER_CONFLICT`
- Rollback verification (`ui_rb_27aab3ec`) → `HTTP 200`, `status=AVAILABLE`
- Idempotent retry (same `Idempotency-Key`) → `HTTP 200`, `status=REGISTERED`, `replayed=true` (same `accountId`)

### Verified Browser Demonstration Tests (`http://127.0.0.1:8080/`, Static Dashboard, `local-demo` Profile)

A beginner-friendly HTML/CSS/vanilla-JS dashboard is served from `prototype/src/main/resources/static/` (`index.html`, `styles.css`, `app.js`). Verified against the hardened loopback-only server (`127.0.0.1:8080`) and emulator (`127.0.0.1:9010`) with `0` console errors and `0` unexpected HTTP errors:
- **Automatic signup checks:** Pre-filled sample (`demo_4ac35e` / `demo_4ac35e@example.com`) auto-checked username and email (`Available`) with a visible `TEST-ONLY` session expiry line and no raw Bearer token in the main view.
- **`Run All Demo Tests` — `8 / 8 Passed` (real backend calls, fresh synthetic `example.com` data):**

| # | Browser Demo Test | HTTP | Time | Result |
|---|---|---:|---:|---|
| 1 | Check new username availability | `200` | `81 ms` | Passed |
| 2 | Create test-only signup session | `200` | `37 ms` | Passed |
| 3 | Check new email availability | `200` | `129 ms` | Passed |
| 4 | Register brand-new account | `201` | `702 ms` | Passed |
| 5 | Reject duplicate username (fresh email) | `409` | `671 ms` | Passed |
| 6 | Reject duplicate email (fresh username) | `409` | `864 ms` | Passed |
| 7 | Confirm rejected username stayed free | `200` | `89 ms` | Passed |
| 8 | Safe retry returns same account | `200` | `332 ms` | Passed |

### Local-Use & Security Verification (Hardened)

- **Port bindings verified (`Get-NetTCPConnection -State Listen`):**
  - `127.0.0.1:8080` — Spring Boot (`server.address: ${SERVER_ADDRESS:127.0.0.1}` in `application.yml` and `application-local-demo.yml`)
  - `127.0.0.1:9010` — Spanner Emulator gRPC (`docker-compose.yml`: `"127.0.0.1:9010:9010"`)
  - `127.0.0.1:9020` — Spanner Emulator REST (`docker-compose.yml`: `"127.0.0.1:9020:9020"`)
- **Test-only auth disabled by default:** `app.auth.dev-token-enabled` defaults to `false` in both `application.yml` and `AppProperties.java`; enabled explicitly via `--spring.profiles.active=local-demo` (`application-local-demo.yml`).
- **Server-side loopback protection on `/api/v1/dev/signup-session`:** Live checks confirmed direct `127.0.0.1` → `HTTP 200`; `X-Forwarded-For`, `Forwarded`, and `X-Real-IP` → `HTTP 403` (`FORBIDDEN_NON_LOCAL_REQUEST`). Non-loopback remote IP also verified `HTTP 403` in `ApiContractMockMvcTest`.
- **Hardened emulator host validation:** `SpannerSchemaInitializer.isLocalEmulatorHost(...)` rejects `@`, `?`, `#`, `\`, embedded whitespace, non-HTTP(S) schemes, non-empty path segments, unbracketed IPv6, and invalid/out-of-range ports.
- **Browser safety:** Frontend restricts interactive actions to `localhost`, `127.0.0.1`, or `[::1]`, keeps dev tokens strictly in JS memory (zero `localStorage`, `sessionStorage`, or cookies), redacts tokens in JSON display/history, and renders text via `textContent` (no `innerHTML`).
- **Secret / PII / generated-file audit:** Zero credentials, real tokens, hardcoded secrets, personal email addresses (only synthetic `@example.com`), or generated files outside gitignored `target/`.

### Known Non-Functional Warning (OpenTelemetry Version Skew)

- During emulator RPC calls, `HeaderInterceptor` logged `WARN: Error recording metrics in onClose` (`3346` occurrences in the 45-test run) with `NoClassDefFoundError: io/opentelemetry/sdk/metrics/ExplicitBucketHistogramOptions`.
- **Cause:** `spring-boot-dependencies:3.5.16` pins `<opentelemetry.version>1.49.0</opentelemetry.version>` (cached in `D:\.m2-repo`), whereas `google-cloud-spanner:6.128.0` declares OpenTelemetry `1.67.0`. The `ExplicitBucketHistogramOptions` class is absent from `opentelemetry-sdk-metrics-1.49.0.jar`.
- **Correctness impact:** Verified via `HeaderInterceptor$1$1.onClose` bytecode that exceptions are caught in `catch (Throwable)`, logged as `WARNING`, and `super.onClose(status, trailers)` is always forwarded unchanged. It affects built-in client metrics logging only — not RPC results, transaction semantics, or data correctness.
- **Not changed offline** because OpenTelemetry `1.67.0` artifacts are not present in `D:\.m2-repo`.

### Scope & Benchmark Disclaimer

- These tests validate application logic, normalization, HTTP contracts, local Spanner Emulator transaction semantics/atomicity, and browser UI flows.
- **Local timings are NOT production-scale benchmarks.** Neither unit tests, PowerShell/browser timings, nor a local single-writer Spanner Emulator run prove production latency, throughput, multi-zone availability, or 10-billion-account scalability.

---

## Git Notes

- `prototype/.gitignore` excludes build outputs (`target/`), logs, IDE metadata, and `.env` / local override files so no generated artifacts are committed.
- Top-level design documents (`../README.md`, `../design-document.md`, `../architecture-decisions.md`) were left unchanged.
