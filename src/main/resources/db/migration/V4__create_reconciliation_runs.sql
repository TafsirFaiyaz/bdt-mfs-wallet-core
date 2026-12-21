-- =============================================================================
-- V4__create_reconciliation_runs.sql
-- Three-Level Ledger Reconciliation Runs & Covering Analytical Indexes
-- (MySQL 8.0 / InnoDB)
--
-- Snapshot Integrity:
--   * ReconciliationService evaluates all 3 invariants inside a single
--     READ ONLY + REPEATABLE_READ transaction so InnoDB MVCC guarantees a
--     consistent point-in-time view without blocking live READ_COMMITTED writes.
--
-- Index Coverage Notes:
--   * idx_ledger_entries_reconcile_global  -> Index-only scan for Check 1 (global zero-sum).
--   * idx_ledger_entries_txn_summary       -> Index-only scan for Check 2 & summary/settlement CTEs.
--   * idx_ledger_entries_reconcile_acct    -> Index-only scan for Check 3 (cached vs ledger replay).
--   * idx_ledger_entries_created_flow      -> Index range scan for top-accounts time-window report.
--   * idx_journal_txn_created_type_status  -> Covering index for /reports/transactions/summary.
--   * idx_journal_txn_vdate_type_status    -> Covering index for /reports/daily-settlement.
-- =============================================================================

CREATE TABLE reconciliation_runs (
    id                      BIGINT          NOT NULL AUTO_INCREMENT,
    run_date                DATE            NOT NULL,
    snapshot_at             TIMESTAMP(6)    NOT NULL,
    status                  VARCHAR(16)     NOT NULL,
    total_debits_minor      BIGINT          NOT NULL DEFAULT 0,
    total_credits_minor     BIGINT          NOT NULL DEFAULT 0,
    unbalanced_txn_count    INT             NOT NULL DEFAULT 0,
    drifted_account_count   INT             NOT NULL DEFAULT 0,
    negative_wallet_count   INT             NOT NULL DEFAULT 0,
    discrepancy_details     JSON            NOT NULL,
    duration_ms             BIGINT          NOT NULL DEFAULT 0,
    created_at              TIMESTAMP(6)    NOT NULL DEFAULT CURRENT_TIMESTAMP(6),

    CONSTRAINT pk_reconciliation_runs PRIMARY KEY (id),
    CONSTRAINT chk_reconcile_status CHECK (status IN ('PASSED', 'FAILED')),
    CONSTRAINT chk_reconcile_counts CHECK (
        unbalanced_txn_count >= 0
        AND drifted_account_count >= 0
        AND negative_wallet_count >= 0
        AND duration_ms >= 0
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_reconciliation_runs_date_created ON reconciliation_runs (run_date, created_at);
CREATE INDEX idx_reconciliation_runs_status_created ON reconciliation_runs (status, created_at);

-- Covering & composite indexes for reconciliation and analytical reporting queries
CREATE INDEX idx_ledger_entries_reconcile_global
    ON ledger_entries (direction, amount_minor, signed_amount_minor);

CREATE INDEX idx_ledger_entries_txn_summary
    ON ledger_entries (transaction_id, direction, amount_minor, signed_amount_minor);

CREATE INDEX idx_ledger_entries_reconcile_acct
    ON ledger_entries (account_id, signed_amount_minor);

CREATE INDEX idx_ledger_entries_created_flow
    ON ledger_entries (created_at, account_id, direction, amount_minor);

CREATE INDEX idx_journal_txn_created_type_status
    ON journal_transactions (created_at, txn_type, status, id);

CREATE INDEX idx_journal_txn_vdate_type_status
    ON journal_transactions (value_date, txn_type, status, id);
