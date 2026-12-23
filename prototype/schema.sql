-- Google Spanner GoogleSQL DDL for the 10-Billion-Accounts Availability Prototype.
-- Matches the logical schema defined in ../design-document.md and ../architecture-decisions.md.
--
-- Notes:
-- 1. All three tables live in one Spanner database so a single read-write transaction
--    atomically writes Accounts + username registry row + email registry row + idempotency receipt.
-- 2. Bucket is a STORED generated primary key column computed deterministically by Spanner
--    using FARM_FINGERPRINT(canonical_key) mapped into [0, 1023].
--    Do NOT include `bucket` in INSERT DML column lists; Spanner computes it automatically.
-- 3. No secondary indexes are created in this baseline prototype.

CREATE TABLE Accounts (
    account_id BYTES(16) NOT NULL,
    created_at TIMESTAMP NOT NULL OPTIONS (allow_commit_timestamp = true),
    status     STRING(32) NOT NULL
) PRIMARY KEY (account_id);

CREATE TABLE IdentifierRegistry (
    bucket        INT64 AS (MOD(MOD(FARM_FINGERPRINT(canonical_key), 1024) + 1024, 1024)) STORED,
    canonical_key STRING(320) NOT NULL,
    account_id    BYTES(16) NOT NULL,
    created_at    TIMESTAMP NOT NULL OPTIONS (allow_commit_timestamp = true),
    status        STRING(32) NOT NULL
) PRIMARY KEY (bucket, canonical_key);

CREATE TABLE RegistrationRequests (
    signup_session_id   STRING(128) NOT NULL,
    request_key         STRING(128) NOT NULL,
    payload_fingerprint BYTES(32) NOT NULL,
    account_id          BYTES(16) NOT NULL,
    created_at          TIMESTAMP NOT NULL OPTIONS (allow_commit_timestamp = true),
    expires_at          TIMESTAMP NOT NULL
) PRIMARY KEY (signup_session_id, request_key);
