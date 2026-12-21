-- =============================================================================
-- V2__create_idempotency_keys.sql
-- Stripe / Brandur Style Idempotency Protection Layer (MySQL 8.0 / InnoDB)
--
-- Guarantees:
--   * Exactly-once ledger mutation per (actor_id, idempotency_key) pair.
--   * Request fingerprint (SHA-256 of canonical method + path + sorted JSON)
--     rejects accidental key reuse with altered payloads (HTTP 422).
--   * Short-lived lease (locked_until) enables safe crash recovery if a worker
--     dies mid-flight while status = 'IN_PROGRESS'.
--   * Atomic finalization: ledger posting and idempotency_keys COMPLETED update
--     commit inside the same MySQL transaction, linking transaction_id via FK.
--   * Indexed expires_at supports low-impact batched cleanup (LIMIT 1000).
-- =============================================================================

CREATE TABLE idempotency_keys (
    id                   BIGINT                                                 NOT NULL AUTO_INCREMENT,
    actor_id             BIGINT                                                 NOT NULL,
    idempotency_key      VARCHAR(128)                                           NOT NULL,
    request_hash         CHAR(64)                                               NOT NULL,
    status               ENUM('IN_PROGRESS', 'COMPLETED', 'FAILED_TERMINAL')    NOT NULL,
    response_status_code INT                                                    NULL,
    response_body        JSON                                                   NULL,
    transaction_id       BIGINT                                                 NULL,
    locked_until         TIMESTAMP(6)                                           NOT NULL,
    expires_at           TIMESTAMP(6)                                           NOT NULL,
    created_at           TIMESTAMP(6)                                           NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at           TIMESTAMP(6)                                           NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),

    CONSTRAINT pk_idempotency_keys PRIMARY KEY (id),
    CONSTRAINT uq_actor_idem_key UNIQUE (actor_id, idempotency_key),
    CONSTRAINT fk_idempotency_keys_txn FOREIGN KEY (transaction_id) REFERENCES journal_transactions (id)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_idempotency_expires_at ON idempotency_keys (expires_at);
CREATE INDEX idx_idempotency_txn_id ON idempotency_keys (transaction_id);
