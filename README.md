# Chronoforge

[![CI](https://github.com/SajidAnas/chronoforge/actions/workflows/ci.yml/badge.svg)](https://github.com/SajidAnas/chronoforge/actions/workflows/ci.yml)
![Java](https://img.shields.io/badge/Java-21-orange)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.1-brightgreen)
![Postgres](https://img.shields.io/badge/PostgreSQL-SKIP%20LOCKED-blue)

A **distributed job queue and scheduler** built on Java 21, Spring Boot, and PostgreSQL — no Redis, no broker. Workers atomically claim jobs with `SELECT … FOR UPDATE SKIP LOCKED`, and a visibility-timeout reaper guarantees **no acknowledged job is ever lost, even when a worker crashes mid-job**.

> **Measured on a laptop (single Postgres, 16 virtual-thread workers):** ~**2,700 jobs/sec**, claim+execute+commit **p99 ≈ 15 ms**, **0 double-processed across 2,000 jobs** (exactly-once effect), and **0 lost across 50 simulated worker crashes** — all asserted by the test suite.

---

## Why it exists

A common job-queue design uses **Redis as the queue + Postgres as the source of truth** — but splitting state across two stores introduces two real correctness bugs:

1. **Dual-write gap** — submitting means `INSERT` (Postgres) then `RPUSH` (Redis) as two non-atomic writes; a crash in between leaves a job persisted but never enqueued.
2. **Lost-on-crash** — a worker `BLPOP`-s the job out of Redis before processing; if it crashes mid-job the job is gone, with no way to recover it.

**Chronoforge removes Redis** and makes Postgres the single source of truth *and* the queue. That one decision eliminates both bugs: submit is a single atomic `INSERT`, and a crashed worker's jobs are reclaimed when their visibility lock expires. Fewer moving parts, stronger guarantees.

---

## Architecture

```mermaid
flowchart LR
  Client -->|POST /jobs| API[API role]
  API -->|INSERT one row| PG[(PostgreSQL<br/>jobs = source of truth + queue)]
  Worker[Worker role<br/>virtual-thread pool] -->|claim: FOR UPDATE SKIP LOCKED| PG
  Worker -->|mark success / retry / dead-letter| PG
  Reaper -->|reclaim expired locks| PG
```

One Spring Boot app; the role (`api` / `worker` / `both`) is chosen by config, so you can run one API node and scale workers horizontally — all coordinating through Postgres, no leader election required.

**Lifecycle:** `PENDING → RUNNING → SUCCESS | FAILED | DEAD_LETTERED`. Retryable failures go back to `PENDING` with a future `run_after` (exponential backoff + jitter); exhausted retries are dead-lettered.

### The three hard parts

- **Atomic claim under contention** — `UPDATE jobs SET status='RUNNING' … WHERE id = (SELECT id … WHERE status='PENDING' AND run_after <= now() ORDER BY run_after FOR UPDATE SKIP LOCKED LIMIT 1) RETURNING *`. `SKIP LOCKED` lets N workers each grab a *different* row with no blocking and no double-processing. A partial index `(run_after) WHERE status='PENDING'` keeps the claim an index scan over only the runnable rows.
- **Crash recovery (visibility timeout + reaper)** — a claimed job is locked until `locked_until`; if its worker dies, a scheduled reaper flips it back to `PENDING`. No heartbeat protocol, just a timestamp.
- **Exactly-once *effect*** — exactly-once *delivery* is impossible across a crash, so execution is at-least-once and the *effect* is made idempotent: the result write + terminal status commit in one transaction, and submission is deduplicated via an `Idempotency-Key`. Honestly framed as **effectively-once**.

---

## Tech stack (every choice is deliberate)

| Layer | Choice | Why |
|---|---|---|
| Language | **Java 21 (LTS)** | Virtual threads are finalized in 21. |
| Web | **Spring MVC on virtual threads** | Workload is DB/IO-bound → simple blocking JDBC scales without WebFlux. |
| Datastore | **PostgreSQL only** | Single source of truth + queue via `SKIP LOCKED`; no dual-write. |
| Claim path | **JdbcTemplate (native SQL)** | Exact control over the contended hot query and its transaction. |
| Reads | **Spring Data JPA** | Ergonomic get/list. |
| Migrations | **Flyway** | Versioned schema. |
| Observability | **Micrometer + Prometheus** (`/actuator/prometheus`) | Throughput, latency, queue depth, retry/DLQ counters. |
| Tests | **JUnit 5 + Testcontainers + Mockito** | Real Postgres in tests — `SKIP LOCKED` can't be faked on H2. |
| Packaging | **Multi-stage Docker + docker-compose** | One image, scale workers with `--scale`. |
| CI | **GitHub Actions** | Builds + runs the Testcontainers suite on every push. |

---

## Quick start

```bash
docker compose up --build           # 1 API node + 2 workers + Postgres
```

API on `http://localhost:8080`. Migrations run on startup.

```bash
# submit a job (payload markers: "fail" -> permanent, "flaky" -> retryable, "slow" -> timeout)
curl -X POST http://localhost:8080/jobs \
  -H 'Content-Type: application/json' \
  -d '{"type":"email","payload":{"to":"alice@example.com"}}'

# idempotent submit — same key returns the same job, never double-enqueues
curl -X POST http://localhost:8080/jobs -H 'Idempotency-Key: order-42' \
  -H 'Content-Type: application/json' -d '{"type":"email","payload":{"to":"a@b.com"}}'

curl http://localhost:8080/jobs/<id>           # status
curl 'http://localhost:8080/jobs?status=SUCCESS&limit=20'
curl http://localhost:8080/jobs/dead           # dead-letter queue
curl -X POST http://localhost:8080/jobs/<id>/requeue
curl http://localhost:8080/actuator/prometheus | grep chronoforge
```

**Job types:** `email`, `image_resize`, `data_transform`.
**Demo crash-safety:** `docker compose kill <worker-container>` mid-load — its in-flight jobs are reclaimed and still complete.

---

## Measured results

Reproduce with `./mvnw verify` (the numbers below are asserted by `BenchmarkIT` / `CrashRecoveryIT`).

| Metric | Result | How measured |
|---|---|---|
| Throughput | **~2,700 jobs/sec** | 2,000 jobs drained by 16 concurrent workers, single Postgres (Testcontainers), laptop |
| Claim+execute+commit latency | **p50 ≈ 5 ms, p99 ≈ 15 ms** | per-`processOne` timing during the run |
| Exactly-once | **0 / 2,000 double-processed** | `count(*) WHERE attempts > 1` after the drain |
| Crash recovery | **0 / 50 lost** | claim-then-abandon 50 jobs, reaper reclaims, healthy worker finishes all |

*Single-node, single-Postgres numbers measured on a developer laptop — honest figures, not aspirational targets. The throughput ceiling is Postgres write/claim contention; past tens-of-thousands/sec the right move is a dedicated broker.*

---

## Testing

```bash
./mvnw test      # fast unit tests (no Docker)
./mvnw verify    # + Testcontainers integration tests (needs Docker)
```

47 tests: retry-policy math, handler/registry/service logic, a `@WebMvcTest` API slice, the `SKIP LOCKED` claim engine (incl. a **300-job / 12-thread exactly-once concurrency test** and lease-ownership tests), full worker lifecycle (success → retry → dead-letter → timeout), a poison-job dead-letter test, an end-to-end HTTP test, a throughput benchmark, and crash recovery.

---

## Roadmap

- Low-latency worker wakeup via Postgres `LISTEN/NOTIFY` (dispatch in ms instead of waiting for the poll interval) — complements `SKIP LOCKED` without reintroducing a second store.
- Optional leader-follower replication to make "distributed" literal.
