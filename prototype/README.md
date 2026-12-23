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

> Never enable `app.auth.dev-token-enabled=true` in production.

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
$env:SPANNER_EMULATOR_HOST = "localhost:9010"
cd "d:\SYSTEAM DESIGH PROJECT\prototype"
mvn spring-boot:run
```

On first startup, `SpannerSchemaInitializer` automatically creates:
- Instance: `test-instance` (`emulator-config`)
- Database: `accounts-db`
- Tables from `schema.sql`: `Accounts`, `IdentifierRegistry`, `RegistrationRequests`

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

Environment checked on the local Windows machine:
- **Java:** `22.0.2` (compiled with `--release 21`)
- **Maven:** `3.9.11` (used `-Dmaven.repo.local=D:\.m2-repo` because `C:` had `0 GB` free)
- **Docker / WSL:** **Unavailable (not installed)** — therefore real **Google Spanner Emulator integration testing could NOT be executed** on this machine.

### Executed (PASSED — Verified From Surefire Reports)

| Test Suite | Tests Run | Failures / Errors / Skipped | Time |
|---|---:|---:|---:|
| `IdentifierNormalizerTest` | 20 | 0 / 0 / 0 | 0.529 s |
| `RegistrationAndAvailabilityServiceTest` (uses `InMemoryAccountStore` test double, **not** Spanner) | 11 | 0 / 0 / 0 | 0.595 s |
| `ApiContractMockMvcTest` (HTTP `200`, `201`, `400`, `401`, `409`, `503`) | 6 | 0 / 0 / 0 | 16.20 s |
| `RateLimiterTest` (token-bucket burst enforcement for `429`) | 1 | 0 / 0 / 0 | 0.014 s |
| `SpannerSchemaInitializerTest` (verifies `classpath:schema.sql` parses into 3 `CREATE TABLE` statements) | 1 | 0 / 0 / 0 | 0.759 s |

**Total executed unit/contract tests:** `39 run, 0 failures, 0 errors, 0 skipped`.

Observed 100-thread concurrency race against `InMemoryAccountStore` test double (NOT Google Spanner):
- `succeeded=1`, `rejected_409=99`, `failed=0`, `dbAccounts=1`, `dbIdentifiers=2`, `dbReceipts=1`

### Not Executed (Blocked by Missing Docker and WSL)

- `SpannerEmulatorIntegrationTest`: **NOT executed (`Tests run: 0`)** — aborted in `@BeforeAll` because Docker and WSL are not installed on this Windows machine and `localhost:9010` was unreachable. Real Google Spanner Emulator DDL execution, transaction retries (`ABORTED`), and database-level concurrency verification remain **pending** until Docker Desktop is installed and `docker compose up -d` is run.

### Scope Reminder

- These unit/contract tests validate application logic, normalization, HTTP contracts, and an in-memory rollback double only.
- Neither these unit tests nor a local Spanner Emulator run prove production latency, throughput, multi-zone availability, or 10-billion-account scalability.

---

## Git Notes

- `prototype/.gitignore` excludes build outputs (`target/`), logs, IDE metadata, and `.env` / local override files so no generated artifacts are committed.
- Top-level design documents (`../README.md`, `../design-document.md`, `../architecture-decisions.md`) were left unchanged.
