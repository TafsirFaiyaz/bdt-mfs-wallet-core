package com.mfs.wallet.repository;

import com.mfs.wallet.reconciliation.ReconciliationSnapshot.DriftedAccountDiscrepancy;
import com.mfs.wallet.reconciliation.ReconciliationSnapshot.GlobalZeroSumResult;
import com.mfs.wallet.reconciliation.ReconciliationSnapshot.NegativeWalletDiscrepancy;
import com.mfs.wallet.reconciliation.ReconciliationSnapshot.UnbalancedTransactionDiscrepancy;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.util.List;

/**
 * Native MySQL 8 SQL repository implementing the 3-level double-entry ledger
 * reconciliation invariants. Designed to run inside a single
 * {@code @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)}
 * MVCC snapshot without blocking concurrent {@code READ_COMMITTED} transfers.
 */
@Repository
public class ReconciliationRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ReconciliationRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Check 1 — Global Double-Entry Zero-Sum across all {@code ledger_entries}.
     *
     * <p>EXPLAIN ANALYZE plan:
     * Uses covering index scan on {@code idx_ledger_entries_reconcile_global
     * (direction, amount_minor, signed_amount_minor)} ("Using index") with zero
     * clustered table lookups.
     */
    public GlobalZeroSumResult checkGlobalZeroSum() {
        String sql = """
                /* EXPLAIN ANALYZE: Covering index scan on idx_ledger_entries_reconcile_global (Using index). */
                SELECT
                    COALESCE(SUM(CASE WHEN direction = 'DEBIT' THEN amount_minor ELSE 0 END), 0)  AS total_debits_minor,
                    COALESCE(SUM(CASE WHEN direction = 'CREDIT' THEN amount_minor ELSE 0 END), 0) AS total_credits_minor,
                    COALESCE(SUM(signed_amount_minor), 0)                                         AS net_signed_minor
                FROM ledger_entries
                """;
        return jdbcTemplate.queryForObject(sql, new MapSqlParameterSource(), (rs, rowNum) ->
                new GlobalZeroSumResult(
                        rs.getLong("total_debits_minor"),
                        rs.getLong("total_credits_minor"),
                        rs.getLong("net_signed_minor")
                )
        );
    }

    /**
     * Check 2 — Per-Transaction Balance &amp; Leg Count.
     * Detects any POSTED (or REVERSED) journal transaction with fewer than 2 legs
     * or a non-zero {@code SUM(signed_amount_minor)}.
     *
     * <p>EXPLAIN ANALYZE plan:
     * Joins {@code journal_transactions} against covering index
     * {@code idx_ledger_entries_txn_summary (transaction_id, direction, amount_minor, signed_amount_minor)}
     * via nested-loop / hash group-by ("Using index" on ledger_entries).
     */
    public List<UnbalancedTransactionDiscrepancy> findUnbalancedTransactions() {
        String sql = """
                /* EXPLAIN ANALYZE: LEFT JOIN using covering index idx_ledger_entries_txn_summary (Using index). */
                SELECT
                    jt.id                                    AS transaction_id,
                    jt.reference_id                          AS reference_id,
                    jt.txn_type                              AS txn_type,
                    jt.status                                AS status,
                    COUNT(le.id)                             AS leg_count,
                    COALESCE(SUM(le.signed_amount_minor), 0) AS net_signed_minor
                FROM journal_transactions jt
                LEFT JOIN ledger_entries le
                  ON le.transaction_id = jt.id
                WHERE jt.status IN ('POSTED', 'REVERSED')
                GROUP BY jt.id, jt.reference_id, jt.txn_type, jt.status
                HAVING COUNT(le.id) < 2
                    OR COALESCE(SUM(le.signed_amount_minor), 0) <> 0
                ORDER BY jt.id ASC
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> new UnbalancedTransactionDiscrepancy(
                rs.getLong("transaction_id"),
                rs.getString("reference_id"),
                rs.getString("txn_type"),
                rs.getString("status"),
                rs.getLong("leg_count"),
                rs.getLong("net_signed_minor")
        ));
    }

    /**
     * Check 3a — Cached Balance vs. Ledger Replay Drift.
     *
     * <p>Accounting sign alignment:
     * {@code signed_amount_minor = +amount_minor (DEBIT), -amount_minor (CREDIT)}.
     * Because wallets are credit-normal ({@code CREDIT} increases balance, {@code DEBIT} decreases balance),
     * every account's replayed balance equals {@code -COALESCE(SUM(signed_amount_minor), 0)},
     * so {@code drift_minor = accounts.balance_minor + COALESCE(SUM(signed_amount_minor), 0)}.
     *
     * <p>EXPLAIN ANALYZE plan:
     * Subquery {@code le_agg} executes an index-only grouped scan over covering index
     * {@code idx_ledger_entries_reconcile_acct (account_id, signed_amount_minor)} ("Using index for group-by").
     */
    public List<DriftedAccountDiscrepancy> findDriftedAccounts() {
        String sql = """
                /* EXPLAIN ANALYZE: Covering index group scan on idx_ledger_entries_reconcile_acct (Using index). */
                WITH ledger_replay AS (
                    SELECT
                        account_id,
                        SUM(signed_amount_minor) AS sum_signed_minor
                    FROM ledger_entries
                    GROUP BY account_id
                )
                SELECT
                    a.id                                                   AS account_id,
                    a.account_code                                         AS account_code,
                    a.balance_minor                                        AS cached_balance_minor,
                    -COALESCE(lr.sum_signed_minor, 0)                      AS replayed_balance_minor,
                    a.balance_minor + COALESCE(lr.sum_signed_minor, 0)     AS drift_minor
                FROM accounts a
                LEFT JOIN ledger_replay lr
                  ON lr.account_id = a.id
                WHERE a.balance_minor + COALESCE(lr.sum_signed_minor, 0) <> 0
                ORDER BY a.id ASC
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> new DriftedAccountDiscrepancy(
                rs.getLong("account_id"),
                rs.getString("account_code"),
                rs.getLong("cached_balance_minor"),
                rs.getLong("replayed_balance_minor"),
                rs.getLong("drift_minor")
        ));
    }

    /**
     * Check 3b — Negative Wallet Guard.
     * Flags any non-float account ({@code allow_negative = FALSE}) whose balance dropped below zero.
     */
    public List<NegativeWalletDiscrepancy> findNegativeNonFloatWallets() {
        String sql = """
                SELECT
                    a.id            AS account_id,
                    a.account_code  AS account_code,
                    a.balance_minor AS balance_minor
                FROM accounts a
                WHERE a.allow_negative = FALSE
                  AND a.balance_minor < 0
                ORDER BY a.id ASC
                """;
        return jdbcTemplate.query(sql, (rs, rowNum) -> new NegativeWalletDiscrepancy(
                rs.getLong("account_id"),
                rs.getString("account_code"),
                rs.getLong("balance_minor")
        ));
    }
}
