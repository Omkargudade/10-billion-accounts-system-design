# 10 Billion Accounts — Architecture Decision Record

**Status:** Recommended baseline design for submission; implementation and benchmarks pending.  
**Challenge:** Check username/email availability at 10-billion-account scale in milliseconds, prevent competing registrations from claiming the same identifier, and bound memory consumption.  
**Date:** 22 December 2026

## 1. Executive decision

Use stateless Java/Spring Boot services in one region with a regional Google Spanner SSD-backed database as the single logical authority for globally unique identifiers. Spanner manages physical splits, replication and transactional coordination. Store canonical identifier keys in a compact registry and perform strong point reads. Register both identifiers, a minimal account row and a successful idempotency receipt in one serializable read-write transaction. Do not rely on an application mutex, distributed cache lock, Bloom filter or an earlier availability response for ownership.

Use a bounded, optional Redis cache for frequently requested immutable taken usernames. Consider a partitioned Bloom filter only as a separately labelled, freshness-bounded advisory hint after measuring the baseline. No full in-memory identifier set is required. The system prioritizes uniqueness over accepting writes when the authority is unavailable.

This selects one logical write authority, not one machine. Clients can be anywhere, but there is no claim of sub-10-ms internet round-trip latency worldwide.

## 2. Evidence, assumptions and targets

| Classification | Item |
|---|---|
| Given challenge | 10 billion accounts; fast identifier lookups; no duplicate simultaneous claims; memory efficiency |
| Verified capability | Spanner supports externally consistent serializable transactions, strong reads, indexed primary keys, automatic key-range splits and replicated regional storage [1–5] |
| Verified limitation | DynamoDB MRSC does not support transaction APIs; MREC transactions only have regional atomicity [6] |
| Verified limitation | Vitess TwoPC supports atomic cross-shard commit but not full cross-shard isolation [7] |
| Design assumption | One username and one email per account; fixed canonicalization v1; globally unique namespace for each type |
| Design assumption | 100 million signup attempts/day, eight single-identifier checks/attempt, 10x peak |
| Design assumption | Regional services and database; three zones; full-region outage is not tolerated by this baseline |
| Proposed SLO, untested | Regional server-side lookup p99 <= 10 ms; registration p99 <= 200 ms; 99.99% monthly successful-service availability |
| Proposed load, untested | 100,000 lookup requests/s and 12,000 registration attempts/s simultaneously |
| Out of scope | Authentication/password storage, mail delivery implementation, profiles, renames, deletion/reuse workflow, global active-active deployment |

Latency is measured from service ingress to response, including queueing and database calls, excluding the user's WAN. Count timeouts and unexpected errors against availability; expected invalid input/identifier conflicts are not outages. Rate-limit deliberate abuse separately from legitimate traffic and report legitimate throttling. The correctness target is an invariant, not a percentile. Targets are not vendor promises or observed results.

Email ownership verification is a security prerequisite handled by a surrounding signup workflow; its delivery latency is outside the lookup SLO. A public endpoint must not reveal arbitrary email membership. Define the verified API access policy before deployment.

## 3. Alternatives and rationale

| Database | Correctness approach | Benefits | Limits / decision |
|---|---|---|---|
| Google Spanner | Strong point reads and serializable transaction across all affected keys | Managed splits/replicas, SQL, external consistency | Chosen: avoids custom global coordination; cost, cloud dependency, coordination latency remain |
| CockroachDB | Serializable distributed transactions and unique keys | Suitable distributed SQL; managed or self-hosted | Close alternative; retries and ambiguous commits need explicit handling [8]; deployment/placement and price need evaluation |
| Regional DynamoDB | Conditional Put of each identifier, account and receipt in TransactWriteItems | Managed partitioning; simple key-value access | Valid alternative if a single region is sufficient; no relational constraints across arbitrary items; careful key design. MRSC is NOT compatible with TransactWriteItems, and MREC remote replicas can observe partial replication [6] |
| MySQL + Vitess | Identifier-based routing and unique local keys; explicit TwoPC across shards | Familiar SQL, resharding and routing via Vindexes | More operational control and complexity; TwoPC adds latency and does not give full cross-shard isolation [7,9] |
| Manual MySQL sharding | Unique key insertion on designated shard | Familiar and durable | Need to solve atomic claims across username/email/account shards, failover fencing, resharding and retries ourselves |

Reject: SELECT-then-INSERT without an authoritative unique key; per-JVM locks; Redis SET NX as sole ownership authority; stale read replicas as exact absence authority; last-writer-wins cross-region writes.

Spanner is selected for correctness and simplicity of coordination, not proven superiority in latency/cost. Regional DynamoDB could satisfy the baseline and CockroachDB could offer greater portability; reconsider if cost or infrastructure constraints change.

## 4. High-level design

```mermaid
flowchart TD
    C[Signup client] --> L[Regional load balancer]
    L --> G[Gateway: validation, signup authorization, rate limits]
    G --> A[Availability service]
    G --> R[Registration service]
    A -->|Strong point read| S[(Regional Spanner)]
    R -->|One atomic transaction| S
    A -. optional hot taken lookup .-> K[Bounded Redis cache]
    S -. optional change stream .-> W[Derived-state updater]
    W -.-> K
    W -.-> B[Partitioned Bloom filter: advisory only]
    A -. optional explicitly labelled hint .-> B
```

Spanner stores three logical tables, not three separate independent databases. A regional instance maintains three read-write replicas across distinct zones; two voting replicas form a write quorum [5]. One zone can fail without relying on an asynchronously promoted independent primary. Complete region loss can make this baseline unavailable.

Use a small number of stateless service instances initially; scale horizontally according to measured CPU, concurrency and connection/session usage, with bounded queues and per-instance admission control. With a failed cache, do not allow uncontrolled traffic to flood the database.

## 5. Partitioning and data model

Logical schema (not migration-ready DDL):

| Table | Key and essential fields |
|---|---|
| Accounts | PK: random 16-byte account ID; created_at; status |
| IdentifierRegistry | PK: (bucket, canonical_key); account_id; created_at/status |
| RegistrationRequests | PK: (randomly distributed signup_session_id, request_key); payload fingerprint, account_id, created_at, expires_at |

Canonical key = type prefix plus canonical value, e.g. `u:alice` or `e:alice@example.com`.
Bucket = nonnegative deterministic hash of **the complete canonical key** modulo a fixed 1,024 logical buckets (initial planning choice, not physical shard count).

Prefer a database-generated bucket using a deterministic GoogleSQL expression such as `MOD(MOD(FARM_FINGERPRINT(canonical_key),1024)+1024,1024)`. Keep the canonical key in the primary key. Spanner supports generated primary-key columns and requires the generated key components for direct Read APIs [3,10]. Use exactly the same canonicalization and bucket calculation in queries/writes, validate cross-language hash test vectors or compute within SQL, and verify a single-key seek with query plans. This illustrative expression/schema must be tested against the selected dialect and client before coding.

Two unrelated keys can share a bucket (or a hash) without being mistaken for duplicates: the complete key distinguishes them. Identical canonical keys cannot land in different buckets. Restrict registry writes to the registration service, never accept a bucket supplied by the client, and coordinate any canonicalization/schema migration. Retain all invariant fields in one database.

Spanner distributes the ordered primary key space into physical splits, which grow and move independently of the 1,024 logical bucket values. Do not implement modulo physical-server-count routing. Random account IDs and high-entropy signup session IDs avoid monotonically increasing leading keys. Hashing balances distinct keys, not many requests for the *same* key. Use coalescing/rate limits on hot reads and reject excessive competing writes. Prewarm representative data and scale capacity ahead of flash traffic; monitor split/key hotspots. Avoid secondary indexes unless a measured access path needs them.

Policy v1: trim username input, validate ASCII letters/digits/underscore, 3–30 characters, lowercase with Locale.ROOT; emails use a bounded, explicitly supported ASCII subset, lowercase domain and preserve local-part case. No universal dot stripping or plus-tag removal. Email uniqueness means canonical address strings, not necessarily one human or mailbox per account. Verify email control before claim. Case rules and support for internationalized email are product decisions. No identifier release/rename in the challenge baseline; before production, design privacy-compliant deletion/reuse, cache invalidation and retention. Do not assume indefinite retention is permitted.

## 6. API and lookup flow

| Endpoint | Contract |
|---|---|
| POST /api/v1/availability/username | Validated, normalized point lookup; returns AVAILABLE or TAKEN, not a reservation |
| POST /api/v1/availability/email | Exact availability only for an authorized, ownership-verified signup session for that address; no unrestricted public email oracle |
| POST /api/v1/register | Requires scoped Idempotency-Key and verified signup context; returns committed account or safe conflict/retry outcome |

Prefer POST bodies to avoid placing PII in URLs; this does not replace TLS or log redaction. Public email onboarding may return a uniform status/body/timing profile and proceed through verification before disclosing exact results, to reduce enumeration [11]. Invalid input -> 400; owned identifier -> 409 in the authorized flow (generic email conflict); overload -> 429; unknown/unavailable authority -> 503 with retry guidance. Do not map timeout to AVAILABLE. Replayed success returns the original account ID and documented successful response.

Baseline: validate -> canonicalize -> derive full key -> strong point read from Spanner -> return AVAILABLE if absent at read time, TAKEN if present. Spanner strong reads observe commits preceding the operation [4]. A later concurrent write can still win; no availability response is a reservation. If both identifiers are checked as one API call and a common snapshot is required, use one strong read-only transaction; capacity calculations count individual key checks.

## 7. Registration algorithm and proof

Use the Spanner Java client read-write transaction runner via Spring Boot; do not assume a generic @Transactional annotation alone supplies distributed retry/commit semantics.

```text
register(request, verified_signup_session, idempotency_key):
  Validate authorization, mailbox proof and request/session expiry.
  Canonicalize username/email; compute request fingerprint.
  Generate candidate random account ID once, outside retry callback.
  Run bounded, serializable Spanner read-write transaction:
    Read idempotency receipt using session + key.
    If receipt exists:
      If fingerprint differs: return key-reuse conflict.
      Otherwise: return stored successful result.
    INSERT minimal account (candidate ID).
    INSERT username registry row (full canonical key, candidate ID).
    INSERT email registry row (full canonical key, candidate ID).
    INSERT idempotency receipt (fingerprint, result, expiry).
    Commit all changes together.
  Return success only after confirmed commit.
```

Use INSERT, never UPSERT / INSERT_OR_UPDATE for ownership. Unique violation aborts the whole transaction. A concurrently created receipt may be the source of a conflict; after rollback, strongly read the receipt to distinguish same-request replay from a genuinely competing identifier. Retry ABORTED with jitter and bounded total deadline. For timeout during commit or ambiguous transport result, strongly read receipt; if absent, the original transaction may still be in flight. Retrying the same scoped key is safe because receipt and claims are committed together. If unresolved, return retryable unknown, not definitive failure; client must reuse key. Document retry timeout configuration rather than relying on long client-library defaults [12].

For simultaneous A/B attempting the same username, both resolve to exactly the same registry primary key. Serializable transactions and exclusive key ownership prevent both committing that key. If either email already exists, none of a failed transaction's new rows commit. Distinct usernames sharing an email are similarly mutually exclusive. Induction: starting from a unique registry, every committed INSERT adds only absent keys, every failed transaction changes none, and every replay returns the existing committed account. Safety holds regardless of cache state. Restrict all writers to this transaction and do not bypass it during recovery.

Idempotency is scoped to a high-entropy server-authorized signup session and client key. Fingerprint canonical request and other business-significant fields; preserve result for the advertised 24-hour retry window. Authenticate access to receipts. Reject mismatched payloads and expired sessions; do not silently issue new keys on retries. Expire receipts only after supported retry window plus operational cleanup margin; assume a 24-hour nominal retained population for sizing. No external mail or cache side effects inside a retried callback.

## 8. Memory and performance optimization

- Default: keep complete identity registry durably in SSD-backed Spanner; no per-service full data copy. Bound application heap, thread/connection/session pools, in-flight work and queues. Account for native/allocator/replication memory.
- Optional exact hot cache: cache only verified TAKEN **usernames** that cannot be released in v1. Cache misses require strong DB reads. If future reuse is possible, positive cache answers must become advisory or be revalidated. Avoid raw emails in Redis. Illustrative aggregate primary cache cap 4 GB; shard it, configure maxmemory/LFU and leave physical RAM headroom for replicas, allocator and buffers [13]. A cache miss or eviction never implies availability.
- Optional Bloom filter: 20B keys at 0.1% false positive target, optimal m = -n ln(p)/(ln 2)^2 = 287.55B bits, ~35.94 GB raw, k ~10 hash probes. At 1% the corresponding raw size is ~23.96 GB. Partition by logical bucket; at 1,024 buckets the mean is ~35.1 MB per bucket at 0.1%, before skew/overhead. One complete logical filter copy, not per API server. Three copies would use ~108 GB raw; two generations during rebuild may double memory again. Reserve capacity with growth headroom, monitor saturation and rebuild; isolate filter memory from evictable cache [14].
- Bloom positive is "possibly present"; verify in DB. Bloom negative is absence only from the represented set. Never use a stale filter for a strong absence result. If product accepts hints, use a consistent snapshot plus change streams, replay changes, track per-partition progress/watermarks and swap generations only after validated coverage [15]. Return an explicit LIKELY_AVAILABLE/asOf hint for valid negative results with a proposed max lag of 2 seconds; bypass when lag/coverage is unknown, after stream gaps, or during rebuild. Baseline exact API does not depend on this optimization. Enable only if measured DB load savings justify operational/memory costs.
- Debounce repeated typing on the client, enforce per-session/IP limits and bounded admission. No unbounded negative cache for arbitrary attacker-generated identifiers.

## 9. Revised capacity model

All figures use decimal units and assumptions from the report (pp. 3–5), revised to match this schema. The assumed row sizes are engineering allowances, not actual Spanner storage measurements.

| Quantity | Calculation | Estimate |
|---|---|---:|
| Identifiers | 10B * 2 | 20B |
| Username + email bytes only | 10B * (20 + 40) | 600 GB |
| Registry logical storage | 20B * 80 bytes (including key/reference/initial overhead allowance) | 1.60 TB |
| Minimal account rows | 10B * 64 bytes | 0.64 TB |
| Successful idempotency receipts, conservative 24h upper bound | 100M * 128 bytes | 12.8 GB |
| Total modeled logical storage | 1.60 + 0.64 + 0.0128 | 2.2528 TB |
| Three replicated copies, illustrative | 2.2528 * 3 | 6.7584 TB |
| Plus 30% planning allowance | 6.7584 * 1.30 | 8.79 TB |

These physical-equivalent estimates exclude backups, full profiles, PITR history, change streams, cleanup lag and unmodeled metadata. They do not represent Spanner's billable storage metric. The earlier 680 GB raw account estimate and 6.552 TB total used a different schema/8-byte ID and are obsolete. Do not add old indexes on top of estimates that already include an index allowance.

Traffic: 100M attempts/day / 86,400 = 1,157.4 attempts/s average. Eight checks each gives 800M/day or 9,259.3 lookups/s average. 10x peak = ~92,593 lookup/s and ~11,574 attempts/s. Round up to 100K and 12K respectively. This is a stress scenario, not a claim that all attempts succeed or account growth is sustainable. At 12K successful unique registrations/s, four inserted rows/registration imply 48K row inserts/s, plus receipt cleanup, reads, replica coordination, retries and optional change capture. Transaction QPS is not row/s throughput. At 100K checks/s and assumed 500-byte request + 200-byte response, external payload traffic = 70 MB/s = 560 Mbps, excluding protocol/internal traffic.

If 1,024 buckets were perfectly balanced, mean registry count ~19.53M keys/bucket. This is *not* a physical-machine sizing rule and skew matters. At 100K checks/sec and 80% measured eligible cache hits, 20K direct reads/sec would remain; hit rate is not known. Size the database for the uncached baseline or explicitly rate-limit degraded traffic.

Google publishes approximate regional SSD single-row throughput under reference conditions [16]. Do not multiply a single benchmark by four rows and present an exact node count, nor use write batching latency figures as a registration SLA. Provision through mixed-workload load tests, including failover and retry amplification. Costs depend on processing units, database and backup storage, egress, request volume, and optional Redis/stream jobs; compare quotes for matching region/edition. No cloud infrastructure is purchased or deployed for this design.

## 10. Reliability and recovery

| Failure | Response |
|---|---|
| API instance dies | Route to healthy instance; retry registration with same key |
| Redis/filter fails or lags | Bypass optimization; bounded DB admission, reject overload safely |
| One zone fails | Database quorum can continue; validate failover latency/error rates |
| Quorum unavailable | Fail closed: no new ownership decisions; lookup returns UNKNOWN/503 |
| Timeout after commit | Reconcile scoped idempotency receipt; retry same key if ambiguous |
| Entire region lost | Baseline unavailable; do not promote stale independent database for writes |
| Data corruption or operator error | PITR + scheduled backups and restore drills; fence previous writers before recovery |

Regional redundancy is not region disaster recovery. Set up off-region backup copies if recovery from region loss is required [17]; backup restore can lose changes made since recovery point. Never reopen registration against an older snapshot without reconciling all acknowledged claims, preventing split brain, and validating registry invariants. Require a recoverable authoritative commit history or remain read-only/unavailable. Define RPO/RTO for regional disaster as open policy choices. For zero data loss and regional outage tolerance, choose a supported synchronous multi-region Spanner configuration and rebenchmark latency/cost; do not equate vendor SLA with end-to-end SLO.

## 11. Security and observability

TLS, private database connectivity, service identity/least-privilege IAM, encryption at rest and secure key management. Normalize before any cache lookup or DB insert; use parameterized SQL. Protect email membership from account enumeration: verified session bound to email, generic unauthenticated responses, rate limits, challenge suspicious callers, redact PII in logs/traces and never expose account IDs via availability endpoints. Equalize observable behavior of public email onboarding where practical [11]. Handle privacy and deletion policy explicitly before real deployment. Do not upload genuine personal email datasets or secrets in a public GitHub repository.

Monitor lookup p50/p95/p99 and errors (cache/DB separately), availability and success rate, transaction abort/retry/unknown rates, contention and hotspot distributions, CPU, pool/queue saturation, storage, cache bytes/evictions/hit rate, filter occupancy/false-positive rate/lag, replication and backup recovery signals. Alert on p99 SLO breach, increasing retry rate and anomalous ownership integrity checks. Keep metrics free of raw identifiers.

## 12. Verification plan (not executed)

| Scenario | Expected acceptance criterion |
|---|---|
| 1,000 independent callers, same username, different emails | At most one committed account; exactly one if healthy and a contender completes |
| Distinct usernames, same email | At most one committed email owner |
| Email already taken | No new account or partial username claim |
| Concurrent repeated same request key | One committed account; confirmed replays get same account ID |
| Same key, different payload | Reject misuse; no new account |
| Commit response intentionally dropped | Retry reconciles committed receipt; no duplicate |
| Two different keys in same hash bucket | Both may succeed if full keys differ |
| Case variants of username | Same canonical ownership key |
| Cold and warm data, realistic skew, simultaneous 100K lookups + 12K registration attempts/s | Measure p50/p95/p99, latency/error SLO, throughput, resource usage; report pass/fail honestly |
| Replica/zone fault, cache offline, stale filter | No uniqueness violation; measure degraded throughput and time to recover |
| Backup restore drill | Verify continuity of acknowledged claims before resuming writes |
| Long-run overload, memory and cleanup | No unbounded memory/queue growth; measure TTL lag and retention |

Use synthetic data; start with a local small proof of concept, then representative distributed infrastructure. A local prototype or emulator validates API/transaction logic, not production scale or high availability. Test successful committed outcome and independently query the database afterward rather than merely counting HTTP statuses. Report actual environment, dataset, duration, request mix and error rates if measured. No benchmarks are asserted in this document.

## 13. Decisions made after reviewing earlier phases

- Selected Spanner regional instead of previously proposed CockroachDB; both remain technically viable.
- Replaced manual 20-shard example with database-managed splits and fixed logical hash prefixes.
- Replaced incompatible workload estimates with one consistent report-derived model.
- Chose strong reads at baseline, not stale-cache answers or a Bloom filter as authority.
- Added atomic idempotency receipt, explicit retry outcome reconciliation, verified email lookup and region outage policy.
- Corrected the MRSC and Vitess transaction caveats. Added realistic memory caps and filter copy/rebuild overhead.
- Provisional SLOs, 1,024 buckets, row sizes, retention, region choice, normalization and no-reuse scope are author-proposed assumptions. Seek stakeholder review before production.
- Remaining submission: expand this record into final design document if desired, preserve authentic complete challenge-related AI conversation in HTML, add repository README and review personal-data disclosure before sharing. No prototype or benchmarking is mandatory in the original brief.

## References

The uploaded *Research Report: Username and Email Availability at 10-Billion-Account Scale* (19 pages), particularly pp. 3–5 (capacity), 7–10 (concurrency), 13–14 (dual identifiers), 15–18 (failure modes and alternatives), was reviewed along with previous design phases. The following primary documentation was checked for the decisions above:

1. [Spanner transactions](https://docs.cloud.google.com/spanner/docs/transactions)
2. [Spanner TrueTime and external consistency](https://docs.cloud.google.com/spanner/docs/true-time-external-consistency)
3. [Spanner schema design and hashed keys](https://docs.cloud.google.com/spanner/docs/schema-design)
4. [Spanner strong reads](https://docs.cloud.google.com/spanner/docs/reads)
5. [Spanner regional instance configurations](https://docs.cloud.google.com/spanner/docs/instance-configurations)
6. [DynamoDB global tables core concepts — transactions](https://docs.aws.amazon.com/amazondynamodb/latest/developerguide/globaltables-CoreConcepts.html)
7. [Vitess distributed transactions and isolation](https://vitess.io/docs/23.0/reference/features/distributed-transaction/)
8. [CockroachDB transaction patterns and retries](https://docs.cockroachlabs.com/docs/cookbook/transaction-patterns)
9. [Vitess Vindexes](https://vitess.io/docs/reference/vindexes/)
10. [Spanner generated columns](https://docs.cloud.google.com/spanner/docs/generated-column/how-to)
11. [OWASP Authentication Cheat Sheet](https://cheatsheetseries.owasp.org/cheatsheets/Authentication_Cheat_Sheet.html)
12. [Spanner transaction timeouts and retries](https://docs.cloud.google.com/spanner/docs/transaction-timeout)
13. [Redis eviction and memory caps](https://redis.io/docs/latest/develop/reference/eviction/)
14. [Redis probabilistic structures](https://redis.io/docs/latest/stack/bloom/)
15. [Spanner change streams](https://docs.cloud.google.com/spanner/docs/change-streams)
16. [Spanner performance guidance](https://docs.cloud.google.com/spanner/docs/performance)
17. [Spanner backups](https://docs.cloud.google.com/spanner/docs/backup) and [point-in-time recovery](https://docs.cloud.google.com/spanner/docs/pitr)
