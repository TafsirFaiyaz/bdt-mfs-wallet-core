-- =============================================================================
-- V1__init_double_entry_ledger.sql
-- Double-Entry Immutable Financial Ledger Schema (MySQL 8.0 / InnoDB)
--
-- Accounting Convention (Banking / MFS Liability-Normal Wallets):
--   * All monetary quantities are stored strictly as BIGINT minor units (paisa),
--     where 1 BDT = 100 paisa. Floating-point types are strictly forbidden.
--   * ledger_entries.signed_amount_minor is stored as:
--       +amount_minor for DEBIT
--       -amount_minor for CREDIT
--   * Every posted journal_transaction has >= 2 legs whose signed amounts sum to 0:
--       SUM(signed_amount_minor) = 0
--   * Wallet & revenue accounts are credit-normal:
--       CREDIT increases balance_minor (+amount_minor)
--       DEBIT  decreases balance_minor (-amount_minor)
--     Equivalently, for every account:
--       balance_minor = -SUM(signed_amount_minor) = SUM(CREDIT) - SUM(DEBIT)
--   * SYSTEM_FLOAT accounts (e.g., SYS_CASH_IN_FLOAT) have allow_negative = TRUE
--     so funding user wallets via CASH_IN drives the float contra-account negative,
--     keeping SUM(accounts.balance_minor) = 0 across the entire ledger.
--
-- Concurrency & Locking Design:
--   * Application transactions run at READ_COMMITTED and acquire row locks using:
--       SELECT ... FROM accounts WHERE id IN (...) ORDER BY id ASC FOR UPDATE
--   * Sorting account IDs ascending enforces a strict total lock acquisition order,
--     eliminating circular waits (deadlocks) during opposing A->B and B->A transfers.
--   * READ_COMMITTED disables InnoDB next-key gap locks on index lookups, limiting
--     locks strictly to the matched clustered-index primary-key rows.
-- =============================================================================

CREATE TABLE accounts (
    id              BIGINT          NOT NULL AUTO_INCREMENT,
    account_code    VARCHAR(64)     NOT NULL,
    account_type    VARCHAR(32)     NOT NULL,
    currency        CHAR(3)         NOT NULL DEFAULT 'BDT',
    balance_minor   BIGINT          NOT NULL DEFAULT 0,
    version         BIGINT          NOT NULL DEFAULT 0,
    allow_negative  BOOLEAN         NOT NULL DEFAULT FALSE,
    status          VARCHAR(20)     NOT NULL DEFAULT 'ACTIVE',
    created_at      TIMESTAMP(6)    NOT NULL DEFAULT CURRENT_TIMESTAMP(6),
    updated_at      TIMESTAMP(6)    NOT NULL DEFAULT CURRENT_TIMESTAMP(6) ON UPDATE CURRENT_TIMESTAMP(6),

    CONSTRAINT pk_accounts PRIMARY KEY (id),
    CONSTRAINT uk_accounts_code UNIQUE (account_code),
    CONSTRAINT chk_accounts_type CHECK (account_type IN ('USER_WALLET', 'MERCHANT_WALLET', 'SYSTEM_FLOAT', 'FEE_REVENUE')),
    CONSTRAINT chk_accounts_currency CHECK (currency = 'BDT'),
    CONSTRAINT chk_accounts_status CHECK (status IN ('ACTIVE', 'FROZEN', 'CLOSED')),
    -- Hard DB-level overdraft safety net: non-float wallets can never commit a negative balance.
    CONSTRAINT chk_accounts_balance_non_negative CHECK (allow_negative = TRUE OR balance_minor >= 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_accounts_type_status ON accounts (account_type, status);


CREATE TABLE journal_transactions (
    id              BIGINT          NOT NULL AUTO_INCREMENT,
    reference_id    CHAR(36)        NOT NULL,
    txn_type        VARCHAR(32)     NOT NULL,
    status          VARCHAR(20)     NOT NULL,
    reversal_of_id  BIGINT          NULL,
    description     VARCHAR(255)    NULL,
    value_date      DATE            NOT NULL,
    created_at      TIMESTAMP(6)    NOT NULL DEFAULT CURRENT_TIMESTAMP(6),

    CONSTRAINT pk_journal_transactions PRIMARY KEY (id),
    CONSTRAINT uk_journal_txn_reference UNIQUE (reference_id),
    -- Guarantees at the storage engine level that a transaction can be reversed at most once.
    -- In MySQL InnoDB, multiple NULLs are permitted while duplicate non-NULL reversal_of_id fails.
    CONSTRAINT uk_journal_txn_reversal_of UNIQUE (reversal_of_id),
    CONSTRAINT fk_journal_txn_reversal_of FOREIGN KEY (reversal_of_id) REFERENCES journal_transactions (id),
    CONSTRAINT chk_journal_txn_type CHECK (txn_type IN ('P2P_TRANSFER', 'CASH_IN', 'MERCHANT_PAYMENT', 'REVERSAL')),
    CONSTRAINT chk_journal_txn_status CHECK (status IN ('POSTED', 'FAILED', 'REVERSED')),
    CONSTRAINT chk_journal_txn_reversal_link CHECK (
        (txn_type = 'REVERSAL' AND reversal_of_id IS NOT NULL)
        OR (txn_type <> 'REVERSAL' AND reversal_of_id IS NULL)
    )
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_journal_txn_type_created ON journal_transactions (txn_type, created_at);
CREATE INDEX idx_journal_txn_value_date ON journal_transactions (value_date);


CREATE TABLE ledger_entries (
    id                  BIGINT          NOT NULL AUTO_INCREMENT,
    transaction_id      BIGINT          NOT NULL,
    account_id          BIGINT          NOT NULL,
    direction           VARCHAR(10)     NOT NULL,
    amount_minor        BIGINT          NOT NULL,
    signed_amount_minor BIGINT          GENERATED ALWAYS AS (
        CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE -amount_minor END
    ) STORED NOT NULL,
    balance_after_minor BIGINT          NOT NULL,
    created_at          TIMESTAMP(6)    NOT NULL DEFAULT CURRENT_TIMESTAMP(6),

    CONSTRAINT pk_ledger_entries PRIMARY KEY (id),
    CONSTRAINT fk_ledger_entries_txn FOREIGN KEY (transaction_id) REFERENCES journal_transactions (id),
    CONSTRAINT fk_ledger_entries_account FOREIGN KEY (account_id) REFERENCES accounts (id),
    CONSTRAINT chk_ledger_entries_direction CHECK (direction IN ('DEBIT', 'CREDIT')),
    CONSTRAINT chk_ledger_entries_amount_positive CHECK (amount_minor > 0)
) ENGINE=InnoDB DEFAULT CHARSET=utf8mb4 COLLATE=utf8mb4_unicode_ci;

CREATE INDEX idx_ledger_entries_txn ON ledger_entries (transaction_id);
CREATE INDEX idx_ledger_entries_account_created ON ledger_entries (account_id, created_at, id);

-- Enforce ledger append-only immutability at the database engine layer.
-- Corrections must always be posted as compensating REVERSAL transactions.
CREATE TRIGGER trg_ledger_entries_no_update
BEFORE UPDATE ON ledger_entries
FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger_entries is immutable: UPDATE operations are prohibited';

CREATE TRIGGER trg_ledger_entries_no_delete
BEFORE DELETE ON ledger_entries
FOR EACH ROW
SIGNAL SQLSTATE '45000' SET MESSAGE_TEXT = 'ledger_entries is immutable: DELETE operations are prohibited';

-- =============================================================================
-- System Contra & Revenue Accounts (Seeded)
-- =============================================================================
INSERT INTO accounts (account_code, account_type, currency, balance_minor, version, allow_negative, status)
VALUES
    ('SYS_CASH_IN_FLOAT', 'SYSTEM_FLOAT', 'BDT', 0, 0, TRUE, 'ACTIVE'),
    ('SYS_FEE_REVENUE',   'FEE_REVENUE',  'BDT', 0, 0, FALSE, 'ACTIVE');
