
# 10 Billion Accounts — System Design

**Author:** Omkar Gudade

## Problem Statement

Design a scalable username and email availability checking system for 10 billion accounts that responds within milliseconds, prevents duplicate concurrent registrations and uses memory efficiently.

## Documentation

- [System Design Document](design-document.md)
- [Architecture Decisions](architecture-decisions.md)
- [Backend Prototype README](prototype/README.md)
- [Postman Collection](prototype/postman-collection.json)
- [AI Chat History (Antigravity)](ai-chat-history/antigravity-history.html)

## Proposed Technology Stack

- Java and Spring Boot
- Google Spanner
- Redis (optional)
- Bloom Filters (optional)
- Load Balancer
- API Gateway

## System Architecture

```mermaid
flowchart TD
    A[Client] --> B[Load Balancer]
    B --> C[API Gateway]
    C --> D[Availability Service]
    C --> E[Registration Service]
    D --> F[(Google Spanner)]
    E -->|Atomic Transaction| F
    D -. Optional .-> G[Redis]
    D -. Advisory Hints .-> H[Bloom Filter]
```

## Performance and Capacity Targets

| Parameter | Target |
|---|---|
| Total accounts | 10 billion |
| Unique identifiers | 20 billion |
| Peak lookups | 100,000/sec |
| Peak registration attempts | 12,000/sec |
| Lookup latency p99 | 10 ms |
| Estimated logical storage | 2.25 TB |

These are proposed design targets and capacity estimates, not measured benchmark results.

## Key Design Decisions

- Strongly consistent database reads.
- Atomic registration transactions.
- Globally unique identifier keys.
- Idempotent registration retries.
- Memory-efficient storage.
- Multi-zone fault tolerance.

## AI-Assisted Design

ChatGPT and Deep Research were used for requirement analysis, technical research, architecture comparison, capacity estimation and design review.

## Backend Prototype

A correctness-focused **Java 21 / Spring Boot / Google Spanner Emulator** backend prototype is available in [`prototype/`](prototype/README.md) alongside a ready-to-import [Postman collection](prototype/postman-collection.json). It implements:

- Strong point-read availability endpoints for usernames and verified-session emails (`POST /api/v1/availability/username`, `POST /api/v1/availability/email`).
- Atomic registration (`POST /api/v1/register`) writing `Accounts`, username and email claims in `IdentifierRegistry`, and the scoped idempotency receipt in `RegistrationRequests` inside one transaction.
- Policy v1 normalization, deterministic `FARM_FINGERPRINT`-bucketed GoogleSQL DDL (`prototype/schema.sql`), HTTP error mapping (`200`, `201`, `400`, `401`, `409`, `429`, `503`), and a clearly marked test-only signup session helper for local demos.

### Observed Local Test Results

- **Unit and contract tests (PASSED):** `39` tests run, `0` failures, `0` errors, `0` skipped (`IdentifierNormalizerTest`: 20, `RegistrationAndAvailabilityServiceTest`: 11, `ApiContractMockMvcTest`: 6, `RateLimiterTest`: 1, `SpannerSchemaInitializerTest`: 1).
- **100-thread concurrency test (in-memory double, NOT Spanner):** `succeeded=1`, `rejected_409=99`, `failed=0`, `dbAccounts=1`, `dbIdentifiers=2`, `dbReceipts=1`.
- **Google Spanner Emulator integration tests (`SpannerEmulatorIntegrationTest`):** **NOT executed (`Tests run: 0`)** because Docker and WSL were unavailable on the local Windows machine (`localhost:9010` unreachable).

### Prototype Limitations

- Runs as a local correctness prototype only; Redis caching and Bloom filters are intentionally omitted from this baseline.
- Email ownership verification is simulated via a **test-only** local token endpoint (`app.auth.dev-token-enabled=true`) and must not be used in production.
- Unit and in-memory double results do **not** validate real Spanner transaction execution/retries or prove production latency, throughput, multi-zone fault tolerance, or performance at 10 billion accounts.

## Project Status

System design proposal and local Spring Boot backend prototype (unit/contract verified) completed. Spanner Emulator integration testing (requires Docker/WSL), production deployment, and performance benchmarking have not been performed.
