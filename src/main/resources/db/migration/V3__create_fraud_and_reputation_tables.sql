-- =============================================================================
-- V3__create_fraud_and_reputation_tables.sql
-- Velocity, Fraud Rules, Immutable Audit & Subjective Logic Reputation Engine
-- (MySQL 8.0 / InnoDB)
--
-- Design Notes:
--   * fraud_rules_config stores tunable thresholds/weights in MySQL so risk ops
--     can adjust limits or toggle rules dynamically without redeployment.
--   * fraud_audit_events is append-only (UPDATE/DELETE blocked via triggers) and
--     written inside REQUIRES_NEW so BLOCKED attempts persist even when the outer
--     ledger transaction rolls back.
--   * account_risk_profiles enforces the Subjective Logic simplex invariant
--     (belief + disbelief + uncertainty = 1.0000) at the database engine layer.
--   * Composite index idx_ledger_entries_velocity (account_id, direction, created_at)
--     keeps rolling velocity/structuring/anomaly window queries sub-5ms.
-- =============================================================================

CREATE TABLE fraud_rules_config (
    rule_code       VARCHAR(64)     NOT NULL,
    enabled         BOOLEAN         NOT NULL DEFAULT TRUE,
    threshold_value BIGINT          NOT NULL,
    window_seconds  INT             NOT NULL DEFAULT 0,
    risk_weight     INT             NOT NULL,
    action_on_hit   VARCHAR(16)     NOT NULL,
    description     VARCHAR(255)    NULL,
    updated_at      TIMESTAMP(6)    NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),

    CONSTRAINT pk_fraud_rules_config PRIMARY KEY (rule_code),
    CONSTRAINT chk_fraud_rules_threshold CHECK (threshold_value > 0),
    CONSTRAINT chk_fraud_rules_window CHECK (window_seconds >= 0),
    CONSTRAINT chk_fraud_rules_weight CHECK (risk_weight >= 0 AND risk_weight <= 100),
    CONSTRAINT chk_fraud_rules_action CHECK (action_on_hit IN ('FLAG', 'BLOCK'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;


CREATE TABLE fraud_audit_events (
    id                      BIGINT          NOT NULL AUTO_INCREMENT,
    transaction_ref_id      CHAR(36)        NULL,
    account_id              BIGINT          NOT NULL,
    counterparty_id         BIGINT          NOT NULL,
    amount_minor            BIGINT          NOT NULL,
    decision                VARCHAR(16)     NOT NULL,
    total_risk_score        INT             NOT NULL DEFAULT 0,
    triggered_rules         JSON            NOT NULL,
    account_trust_snapshot  JSON            NOT NULL,
    created_at              TIMESTAMP(6)    NOT NULL DEFAULT CURRENT_TIMESTAMP(6),

    CONSTRAINT pk_fraud_audit_events PRIMARY KEY (id),
    CONSTRAINT chk_fraud_audit_amount CHECK (amount_minor > 0),
    CONSTRAINT chk_fraud_audit_decision CHECK (decision IN ('ALLOW', 'FLAGGED', 'BLOCKED')),
    CONSTRAINT chk_fraud_audit_score CHECK (total_risk_score >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_fraud_audit_account_created ON fraud_audit_events (account_id, created_at);
CREATE INDEX idx_fraud_audit_decision_created ON fraud_audit_events (decision, created_at);
CREATE INDEX idx_fraud_audit_created ON fraud_audit_events (created_at);

-- Immutable audit trail enforcement
CREATE TRIGGER trg_fraud_audit_events_no_update
BEFORE UPDATE ON fraud_audit_events
FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'fraud_audit_events is immutable: UPDATE operations are prohibited';

CREATE TRIGGER trg_fraud_audit_events_no_delete
BEFORE DELETE ON fraud_audit_events
FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'fraud_audit_events is immutable: DELETE operations are prohibited';


CREATE TABLE account_risk_profiles (
    account_id      BIGINT          NOT NULL,
    belief          DECIMAL(5,4)    NOT NULL DEFAULT 0.1000,
    disbelief       DECIMAL(5,4)    NOT NULL DEFAULT 0.0000,
    uncertainty     DECIMAL(5,4)    NOT NULL DEFAULT 0.9000,
    sanction_tier   VARCHAR(20)     NOT NULL DEFAULT 'NONE',
    sanction_until  TIMESTAMP(6)    NULL,
    updated_at      TIMESTAMP(6)    NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),

    CONSTRAINT pk_account_risk_profiles PRIMARY KEY (account_id),
    CONSTRAINT fk_risk_profile_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT chk_risk_belief_range CHECK (belief >= 0.0000 AND belief <= 1.0000),
    CONSTRAINT chk_risk_disbelief_range CHECK (disbelief >= 0.0000 AND disbelief <= 1.0000),
    CONSTRAINT chk_risk_uncertainty_range CHECK (uncertainty >= 0.0000 AND uncertainty <= 1.0000),
    CONSTRAINT chk_risk_simplex_sum CHECK (belief + disbelief + uncertainty = 1.0000),
    CONSTRAINT chk_risk_sanction_tier CHECK (sanction_tier IN ('NONE', 'LIMIT_REDUCED', 'COOLDOWN', 'FROZEN'))
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

-- Fast velocity, structuring, and anomaly window queries (< 5ms)
CREATE INDEX idx_ledger_entries_velocity ON ledger_entries (account_id, direction, created_at);

-- =============================================================================
-- Seed Default Tunable Fraud Rules
-- =============================================================================
INSERT INTO fraud_rules_config (rule_code, enabled, threshold_value, window_seconds, risk_weight, action_on_hit, description)
VALUES
    ('DAILY_OUTFLOW_LIMIT',        TRUE, 5000000,   86400, 60, 'BLOCK', 'Rolling 24h outflow cap (50,000 BDT = 5,000,000 paisa; halved under LIMIT_REDUCED)'),
    ('RAPID_BURST_VELOCITY',       TRUE, 5,            60, 45, 'BLOCK', 'Blocks >= 5 outgoing transfers within 60 seconds'),
    ('STRUCTURING_SMURFING_CHECK', TRUE, 1000000,     600, 40, 'FLAG',  'Flags >= 3 transfers within 10 minutes each in 80%-99% of 10,000 BDT reporting threshold'),
    ('HIGH_AMOUNT_ANOMALY',        TRUE, 5,       2592000, 35, 'FLAG',  'Flags transfer > 5x trailing 30-day average when account uncertainty < 0.5'),
    ('NEW_RECIPIENT_SPIKE',        TRUE, 4,           900, 30, 'FLAG',  'Flags sending to >= 4 distinct new recipients within 15 minutes');
