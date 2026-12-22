
# 10 Billion Accounts — System Design

**Author:** Omkar Gudade

## Problem Statement

Design a scalable username and email availability checking system for 10 billion accounts that responds within milliseconds, prevents duplicate concurrent registrations and uses memory efficiently.

## Documentation

- [System Design Document](design-document.md)
- [Architecture Decisions](architecture-decisions.md)
- AI Chat History — pending upload.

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

## Project Status

System design proposal completed. Production implementation and performance benchmarking have not been performed.
