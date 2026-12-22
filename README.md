# MFS Wallet Core — ACID Double-Entry Ledger, Idempotency, Fraud & Reconciliation Engine

[![CI — Build, MySQL 8 Testcontainers & Concurrency Stress Suite](https://github.com/TafsirFaiyaz/bdt-mfs-wallet-core/actions/workflows/ci.yml/badge.svg)](https://github.com/TafsirFaiyaz/bdt-mfs-wallet-core/actions/workflows/ci.yml)
![Java 21](https://img.shields.io/badge/Java-21-ED8B00?logo=openjdk&logoColor=white)
![Spring Boot 3.3](https://img.shields.io/badge/Spring%20Boot-3.3.5-6DB33F?logo=springboot&logoColor=white)
![MySQL 8.0](https://img.shields.io/badge/MySQL-8.0%20InnoDB-4479A1?logo=mysql&logoColor=white)

## 1. System Overview & Key Guarantees

**MFS Wallet Core** is a production-grade Bangladesh Taka (BDT) Mobile Financial Service (MFS) ledger built on **Java 21**, **Spring Boot 3.3**, **MySQL 8.0 (InnoDB)**, and **Flyway**. It implements the three-table immutable double-entry ledger architecture (Square Books / Modern Treasury pattern) paired with Stripe-style two-phase idempotency, a live-tunable velocity and Subjective Logic fraud engine with rollback-safe audit logging, and a non-blocking `REPEATABLE_READ` MVCC three-level reconciliation suite.

### Non-Negotiable Invariants
- **Exact Integer Minor Units Only:** Every monetary value is stored as `BIGINT` in **paisa** (`1 BDT = 100 paisa`). Floating-point types (`FLOAT`/`DOUBLE`) are strictly prohibited across SQL, JPA entities, and API DTOs.
- **Zero-Sum Double-Entry Accounting:** Every posted transaction contains at least 2 legs in `ledger_entries` with `SUM(signed_amount_minor) = 0` (`+amount_minor` for `DEBIT`, `-amount_minor` for `CREDIT`). System float contra-accounts (`SYS_CASH_IN_FLOAT`, `allow_negative = TRUE`) balance user wallet liabilities so global `SUM(accounts.balance_minor) = 0`.
- **Append-Only Ledger & Audit Immutability:** `ledger_entries` and `fraud_audit_events` enforce immutability at both the repository layer (`@Immutable`, no delete/update methods) and the MySQL storage layer (`BEFORE UPDATE` / `BEFORE DELETE` triggers). Corrections are recorded exclusively as compensating `REVERSAL` transactions constrained by `UNIQUE (reversal_of_id)`.
- **Deadlock-Free Deterministic Locking:** Participating `account_id`s are deduplicated, sorted ascending (`id1 < id2 < ...`), and locked in a single `SELECT ... FROM accounts WHERE id IN (...) ORDER BY id ASC FOR UPDATE` query under `READ_COMMITTED`, eliminating circular waits on concurrent `A -> B` / `B -> A` transfers and minimizing InnoDB gap-lock contention.
- **Database Overdraft Safety Net:** Non-float wallets enforce both application-level balance checks and a MySQL `CHECK (allow_negative = TRUE OR balance_minor >= 0)` constraint.
- **Exactly-Once API Execution:** State-mutating endpoints require an `Idempotency-Key` header, canonicalize JSON payloads into SHA-256 fingerprints, commit ledger rows and `idempotency_keys = COMPLETED` in the **same MySQL transaction**, and recover crashed leases safely via `locked_until`.
- **Rollback-Safe Fraud Auditing & Reputation:** Fraud evaluations and Subjective Logic trust updates (`belief + disbelief + uncertainty = 1.0000`) commit inside `@Transactional(propagation = Propagation.REQUIRES_NEW)` so `BLOCKED` transfers roll back all ledger mutations while durably persisting audit evidence and sanction escalations.
- **Non-Blocking Three-Level Reconciliation:** Daily scheduled (`02:00 Asia/Dhaka`) and on-demand reconciliation verifies global zero-sum, per-transaction balance/leg count, and cached-vs-replay drift inside a single `READ ONLY + REPEATABLE_READ` MVCC snapshot.

---

## 2. Database Schema Diagram

```mermaid
erDiagram
    accounts {
        BIGINT id PK
        VARCHAR account_code UK
        VARCHAR account_type
        CHAR currency
        BIGINT balance_minor
        BIGINT version
        BOOLEAN allow_negative
        VARCHAR status
        TIMESTAMP created_at
        TIMESTAMP updated_at
    }

    journal_transactions {
        BIGINT id PK
        CHAR reference_id UK
        VARCHAR txn_type
        VARCHAR status
        BIGINT reversal_of_id FK, UK
        VARCHAR description
        DATE value_date
        TIMESTAMP created_at
    }

    ledger_entries {
        BIGINT id PK
        BIGINT transaction_id FK
        BIGINT account_id FK
        VARCHAR direction
        BIGINT amount_minor
        BIGINT signed_amount_minor
        BIGINT balance_after_minor
        TIMESTAMP created_at
    }

    idempotency_keys {
        BIGINT id PK
        BIGINT actor_id UK
        VARCHAR idempotency_key UK
        CHAR request_hash
        ENUM status
        INT response_status_code
        JSON response_body
        BIGINT transaction_id FK
        TIMESTAMP locked_until
        TIMESTAMP expires_at
        TIMESTAMP created_at
        TIMESTAMP updated_at
    }

    fraud_rules_config {
        VARCHAR rule_code PK
        BOOLEAN enabled
        BIGINT threshold_value
        INT window_seconds
        INT risk_weight
        VARCHAR action_on_hit
        VARCHAR description
        TIMESTAMP updated_at
    }

    fraud_audit_events {
        BIGINT id PK
        CHAR transaction_ref_id
        BIGINT account_id
        BIGINT counterparty_id
        BIGINT amount_minor
        VARCHAR decision
        INT total_risk_score
        JSON triggered_rules
        JSON account_trust_snapshot
        TIMESTAMP created_at
    }

    account_risk_profiles {
        BIGINT account_id PK, FK
        DECIMAL belief
        DECIMAL disbelief
        DECIMAL uncertainty
        VARCHAR sanction_tier
        TIMESTAMP sanction_until
        TIMESTAMP updated_at
    }

    reconciliation_runs {
        BIGINT id PK
        DATE run_date
        TIMESTAMP snapshot_at
        VARCHAR status
        BIGINT total_debits_minor
        BIGINT total_credits_minor
        INT unbalanced_txn_count
        INT drifted_account_count
        INT negative_wallet_count
        JSON discrepancy_details
        BIGINT duration_ms
        TIMESTAMP created_at
    }

    journal_transactions ||--o| journal_transactions : "reversal_of_id (UK/FK)"
    journal_transactions ||--|{ ledger_entries : "transaction_id"
    accounts ||--o{ ledger_entries : "account_id"
    journal_transactions ||--o{ idempotency_keys : "transaction_id"
    accounts ||--o| account_risk_profiles : "account_id"
```

> **Composite Unique Key:** `idempotency_keys` enforces `UNIQUE KEY uq_actor_idem_key (actor_id, idempotency_key)`.

---

## 3. Atomic Transfer & Idempotency Flow

```mermaid
sequenceDiagram
    autonumber
    participant Client
    participant Interceptor as IdempotencyHeaderInterceptor
    participant IdemSvc as IdempotencyService
    participant IdemStore as IdempotencyStore (REQUIRES_NEW)
    participant Phase2 as Phase2 & LedgerPostingExecutor (READ_COMMITTED)
    participant Fraud as FraudEvaluationService
    participant Audit as FraudAuditService (REQUIRES_NEW)
    participant MySQL as MySQL 8.0 (InnoDB)

    Client->>Interceptor: POST /api/v1/transfers (Idempotency-Key)
    Interceptor->>Interceptor: Validate key (non-empty, <=128 chars)
    Interceptor->>IdemSvc: Forward validated request
    IdemSvc->>IdemSvc: SHA-256 canonicalize (METHOD + PATH + sorted JSON)

    rect rgb(240, 248, 255)
        Note over IdemSvc,MySQL: Phase 1 — Claim / Inspect / Crash Recovery
        IdemSvc->>IdemStore: INSERT idempotency_keys (IN_PROGRESS, locked_until=now+30s)
        IdemStore->>MySQL: COMMIT Phase 1 claim
        alt Duplicate Key (SQLSTATE 23000)
            IdemSvc->>IdemStore: SELECT ... FOR UPDATE (actor_id, idempotency_key)
            alt request_hash mismatch
                IdemStore-->>Client: 422 IDEMPOTENCY_KEY_PAYLOAD_MISMATCH
            else COMPLETED or FAILED_TERMINAL
                IdemStore-->>Client: Stored status/body + Idempotency-Replayed: true
            else IN_PROGRESS & locked_until > NOW()
                IdemStore-->>Client: 409 REQUEST_IN_FLIGHT (Retry-After: 2)
            else IN_PROGRESS & locked_until <= NOW()
                IdemStore->>MySQL: Replay if transaction_id != NULL, else reclaim lease
            end
        end
    end

    IdemSvc->>Audit: ensureRiskProfileExists(senderId) [REQUIRES_NEW before account locks]
    Audit->>MySQL: INSERT IGNORE INTO account_risk_profiles

    rect rgb(245, 255, 245)
        Note over Phase2,MySQL: Phase 2 — Atomic Ledger + Idempotency Finalization (Wrapped by DeadlockRetryExecutor)
        IdemSvc->>Phase2: BEGIN TX (READ_COMMITTED)
        Phase2->>MySQL: SELECT * FROM accounts WHERE id IN (sortedIds) ORDER BY id ASC FOR UPDATE
        Phase2->>Phase2: Validate ACTIVE status, BDT currency, sufficient balance
        Phase2->>Fraud: Evaluate sanctions + 5 live rules from fraud_rules_config
        Fraud->>Audit: Persist fraud_audit_events + update account_risk_profiles [REQUIRES_NEW]
        Audit->>MySQL: COMMIT audit & Subjective Logic (b, d, u, sanction_tier)

        alt Fraud Decision == BLOCKED
            Fraud-->>Phase2: Throw FraudBlockedException (403)
            Phase2->>MySQL: ROLLBACK outer ledger TX (0 ledger rows committed; audit preserved)
            IdemSvc->>IdemStore: Mark idempotency_keys = FAILED_TERMINAL (403)
            IdemSvc-->>Client: 403 FRAUD_BLOCKED
        else Fraud Decision == ALLOW or FLAGGED
            Phase2->>MySQL: INSERT journal_transactions + INSERT ledger_entries (SUM=0)
            Phase2->>MySQL: UPDATE accounts (balance_minor, version)
            Phase2->>MySQL: UPDATE idempotency_keys SET status='COMPLETED', transaction_id=? WHERE locked_until=?
            Phase2->>MySQL: COMMIT atomic Phase 2 TX
            Phase2-->>Client: 200 OK (TransactionResponse)
        end
    end
```

---

## 4. Architectural Decisions & Trade-offs

| Decision | Chosen Approach | Alternative Considered | Rationale & Trade-offs |
| :--- | :--- | :--- | :--- |
| **Monetary Representation** | `BIGINT` minor units (paisa; `1 BDT = 100 paisa`) + `Math.addExact`/`subtractExact` | `DOUBLE` / `FLOAT` or `DECIMAL(19,4)` | Eliminates IEEE-754 binary rounding drift, fits in 8-byte CPU registers, accelerates InnoDB indexes, and avoids scaling bugs. Trade-off: callers must convert display BDT to minor units at the presentation edge. |
| **Concurrency Control** | Pessimistic deterministic locking (`SELECT ... ORDER BY id ASC FOR UPDATE`) + `@Version` defense-in-depth | Pure optimistic locking (`@Version` + retry) | Under hot-wallet contention (e.g., merchant settlements or 50-thread bursts), optimistic locking causes high abort/retry storms. Deterministic ascending PK locking guarantees zero circular waits and predictable linear queuing. Trade-off: holds row locks briefly during transaction execution. |
| **Transaction Isolation Levels** | `READ_COMMITTED` for ledger writes; `REPEATABLE_READ` (`READ ONLY`) for reconciliation | Default `REPEATABLE_READ` everywhere | Under `REPEATABLE_READ`, InnoDB places next-key gap locks that can cause phantom-prevention deadlocks on concurrent writes. `READ_COMMITTED` suppresses gap locks on index lookups while `FOR UPDATE` still performs a current read of committed balances. Meanwhile, `REPEATABLE_READ` gives reconciliation a consistent non-blocking MVCC point-in-time snapshot across all 3 checks. |
| **Idempotency Commit Boundary** | Two-phase claim (`REQUIRES_NEW` `IN_PROGRESS` + lease) followed by atomic ledger + `COMPLETED` finalization in one TX | Redis-only idempotency cache or post-commit DB update | Committing `ledger_entries` and `idempotency_keys = COMPLETED` in the exact same MySQL transaction prevents split-brain double charges on JVM crash. Fenced `WHERE locked_until = :expected` guards against GC-paused zombie workers. Trade-off: adds one fast indexed PK update to the write path. |
| **Fraud Reputation & Audit Durability** | Subjective Logic `(b, d, u)` with `b+d+u=1.0000`, cost-coupled sanctions, and `REQUIRES_NEW` audit commits | Static boolean blocklists or logging inside the outer ledger TX | Modeling epistemic `uncertainty` prevents false positives on brand-new accounts (`HIGH_AMOUNT_ANOMALY` activates only once `u < 0.5`) while smoothly escalating `NONE -> LIMIT_REDUCED -> COOLDOWN -> FROZEN`. `REQUIRES_NEW` ensures blocked attempts survive outer rollback, and pre-seeding `account_risk_profiles` before `accounts FOR UPDATE` prevents MySQL InnoDB FK parent `S`-lock self-deadlocks. |

---

## 5. Quickstart & Reproducing the Stress Tests

### Prerequisites
- **Java 21** (JDK 21)
- **Docker** (Docker Desktop / Docker Engine) for local MySQL 8.0 and Testcontainers suites

### 1. Start the Full Stack (One Command via Docker Compose)
```bash
# Boots MySQL 8.0 (READ-COMMITTED) + multi-stage Spring Boot 3 / Java 21 API container
# Flyway V1–V4 migrations and system account / fraud rule seeds apply automatically
docker compose up --build
```
Verify readiness via `curl -s http://localhost:8080/actuator/health` (`{"status":"UP"}`).

Alternatively, run only MySQL in Docker and launch the API directly on the host:
```bash
docker compose up -d mysql
./mvnw spring-boot:run
```
*(On Windows PowerShell, use `.\mvnw.cmd` instead of `./mvnw`.)*

### 2. Sample API Workflow (`curl`)
```bash
# 1. Create two user wallets and a merchant wallet
curl -s -X POST http://localhost:8080/api/v1/accounts \
  -H "Content-Type: application/json" \
  -d '{"accountCode":"USER-01711000001","accountType":"USER_WALLET"}'

curl -s -X POST http://localhost:8080/api/v1/accounts \
  -H "Content-Type: application/json" \
  -d '{"accountCode":"USER-01711000002","accountType":"USER_WALLET"}'

curl -s -X POST http://localhost:8080/api/v1/accounts \
  -H "Content-Type: application/json" \
  -d '{"accountCode":"MERCH-DHAKA-001","accountType":"MERCHANT_WALLET"}'

# 2. Cash-In 1,000.00 BDT (100,000 paisa) into Wallet ID 3
curl -s -X POST http://localhost:8080/api/v1/cash-in \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: 11111111-1111-4111-8111-111111111111" \
  -d '{"targetAccountId":3,"amountMinor":100000,"description":"Agent cash-in"}'

# 3. P2P Transfer 150.00 BDT (15,000 paisa) from Wallet 3 -> Wallet 4
curl -i -X POST http://localhost:8080/api/v1/transfers \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: 22222222-2222-4222-8222-222222222222" \
  -d '{"fromAccountId":3,"toAccountId":4,"amountMinor":15000,"description":"Lunch split"}'

# 4. Safe network retry with identical Idempotency-Key (returns Idempotency-Replayed: true)
curl -i -X POST http://localhost:8080/api/v1/transfers \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: 22222222-2222-4222-8222-222222222222" \
  -d '{"amountMinor":15000,"toAccountId":4,"fromAccountId":3,"description":"Lunch split"}'

# 5. Merchant Payment 200.00 BDT (20,000 paisa) with 2.00 BDT (200 paisa) fee split
curl -s -X POST http://localhost:8080/api/v1/merchant-payments \
  -H "Content-Type: application/json" \
  -H "Idempotency-Key: 33333333-3333-4333-8333-333333333333" \
  -d '{"payerAccountId":3,"merchantAccountId":5,"amountMinor":20000,"feeMinor":200,"description":"Groceries"}'

# 6. Reverse a posted transaction (double-reversal rejected with 409 via UNIQUE reversal_of_id)
curl -s -X POST http://localhost:8080/api/v1/transactions/2/reverse \
  -H "Content-Type: application/json" \
  -d '{"reason":"Customer dispute"}'

# 7. Trigger Three-Level MVCC Reconciliation & Query Reports / Fraud Audit
curl -s -X POST http://localhost:8080/api/v1/reconciliation/run
curl -s "http://localhost:8080/api/v1/reports/daily-settlement"
curl -s "http://localhost:8080/api/v1/reports/transactions/summary"
curl -s "http://localhost:8080/api/v1/reports/top-accounts?limit=10"
curl -s "http://localhost:8080/api/v1/audit/fraud-events?decision=BLOCKED"
```

### 3. Running Unit & MySQL 8 Testcontainers Stress Tests
```bash
# Run the full unit + real-MySQL 8 Testcontainers test suite
./mvnw test

# Run ONLY the 50-thread concurrency stress benchmark suite
./mvnw test -Dtest=LedgerConcurrencyStressTest
```

### 4. Verified Concurrency Stress Benchmark Results (MySQL 8.0 Testcontainers)

Captured from real **MySQL 8.0 InnoDB** execution in GitHub Actions CI (`ubuntu-latest`, Eclipse Temurin JDK 21, Docker Engine 29.4, Testcontainers `1.21.4`, HikariCP `maximumPoolSize=120`) — **41 / 41 tests passed (0 failures, 0 errors, 0 skipped)**:

| Scenario | Threads | Successes | Expected Rejects | Unexpected Errors | Elapsed ms | Reconciliation |
| :--- | ---: | ---: | ---: | ---: | ---: | :---: |
| **1. Overdraft Prevention** (`50 × 100 BDT` vs `1,000 BDT`) | 50 | 10 | 40 (`422 INSUFFICIENT_FUNDS`) | 0 | 2,833 | `PASSED` |
| **2. Bidirectional Deadlock Torture** (`25 A→B`, `25 B→A`) | 50 | 50 | 0 (`0 deadlocks`) | 0 | 1,930 | `PASSED` |
| **3. Idempotency Storm** (`50` duplicate retries, 1 key) | 50 | 34 (`1 commit + 33 replays`) | 16 (`409 REQUEST_IN_FLIGHT`) | 0 | 257 | `PASSED` |
| **4. Fraud Burst & `REQUIRES_NEW` Audit** (`10` rapid transfers) | 1 | 4 | 6 (`403 FRAUD_BLOCKED`) | 0 | 386 | `PASSED` |

- **Scenario 1:** Wallet A ended at `0` paisa, Wallet B at `100,000` paisa — zero negative balances, zero uncommitted drift.
- **Scenario 2:** All 50 opposing transfers committed with `0` InnoDB deadlocks; conservation invariant `A + B == 1,000,000` paisa held exactly.
- **Scenario 3:** Exactly **1** row inserted into `journal_transactions` and Wallet A debited once (`10,000` paisa); all 34 `200 OK` responses returned the identical transaction ID, and the follow-up sequential retry returned `200 OK` with `Idempotency-Replayed: true`.
- **Scenario 4:** Blocked transfers produced **0** rows in `journal_transactions`/`ledger_entries` while durably committing all **6** `BLOCKED` rows in `fraud_audit_events` and escalating `account_risk_profiles` via `REQUIRES_NEW`.
