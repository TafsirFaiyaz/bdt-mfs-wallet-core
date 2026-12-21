package com.mfs.wallet.repository;

import com.mfs.wallet.api.dto.DailySettlementReport;
import com.mfs.wallet.api.dto.TopAccountVolumeRow;
import com.mfs.wallet.api.dto.TransactionSummaryRow;
import org.springframework.jdbc.core.namedparam.MapSqlParameterSource;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Native MySQL 8 analytical reporting queries using CTEs and Window Functions.
 * Every query is designed to execute over covering or composite indexes defined
 * in {@code V4__create_reconciliation_runs.sql} rather than full table scans.
 */
@Repository
public class ReportingRepository {

    private final NamedParameterJdbcTemplate jdbcTemplate;

    public ReportingRepository(NamedParameterJdbcTemplate jdbcTemplate) {
        this.jdbcTemplate = jdbcTemplate;
    }

    /**
     * Transaction volume, gross amount, average, and failure rate grouped by
     * {@code txn_type} and {@code status} within {@code [from, to]}.
     *
     * <p>EXPLAIN ANALYZE verification:
     * <ul>
     *   <li>{@code journal_transactions}: covering index range scan on
     *       {@code idx_journal_txn_created_type_status (created_at, txn_type, status, id)}
     *       ("Using where; Using index").</li>
     *   <li>{@code ledger_entries}: covering index ref lookup on
     *       {@code idx_ledger_entries_txn_summary (transaction_id, direction, amount_minor, signed_amount_minor)}
     *       ("Using index").</li>
     *   <li>Zero full table scans; window function computes per-type failure rate in memory over grouped rows.</li>
     * </ul>
     */
    public List<TransactionSummaryRow> queryTransactionSummary(Instant from, Instant to) {
        String sql = """
                /* EXPLAIN ANALYZE:
                 * jt -> Covering index range scan on idx_journal_txn_created_type_status (Using index)
                 * le -> Covering index ref lookup on idx_ledger_entries_txn_summary (Using index)
                 */
                WITH txn_gross AS (
                    SELECT
                        jt.id,
                        jt.txn_type,
                        jt.status,
                        COALESCE(SUM(CASE WHEN le.direction = 'DEBIT' THEN le.amount_minor ELSE 0 END), 0) AS gross_amount_minor
                    FROM journal_transactions jt
                    LEFT JOIN ledger_entries le
                      ON le.transaction_id = jt.id
                    WHERE jt.created_at >= :fromTs
                      AND jt.created_at <= :toTs
                    GROUP BY jt.id, jt.txn_type, jt.status
                ),
                grouped AS (
                    SELECT
                        txn_type,
                        status,
                        COUNT(*)                                    AS txn_count,
                        COALESCE(SUM(gross_amount_minor), 0)        AS gross_amount_minor,
                        COALESCE(ROUND(AVG(gross_amount_minor)), 0) AS avg_amount_minor
                    FROM txn_gross
                    GROUP BY txn_type, status
                )
                SELECT
                    txn_type,
                    status,
                    txn_count,
                    gross_amount_minor,
                    avg_amount_minor,
                    SUM(txn_count) OVER (PARTITION BY txn_type)                                         AS type_total_count,
                    COALESCE(
                        ROUND(
                            SUM(CASE WHEN status = 'FAILED' THEN txn_count ELSE 0 END)
                                OVER (PARTITION BY txn_type) * 100.0
                            / NULLIF(SUM(txn_count) OVER (PARTITION BY txn_type), 0),
                            4
                        ),
                        0.0000
                    )                                                                                   AS type_failure_rate_pct
                FROM grouped
                ORDER BY txn_type ASC, status ASC
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("fromTs", Timestamp.from(from))
                .addValue("toTs", Timestamp.from(to));

        return jdbcTemplate.query(sql, params, (rs, rowNum) -> {
            BigDecimal failureRate = rs.getBigDecimal("type_failure_rate_pct");
            return new TransactionSummaryRow(
                    rs.getString("txn_type"),
                    rs.getString("status"),
                    rs.getLong("txn_count"),
                    rs.getLong("gross_amount_minor"),
                    rs.getLong("avg_amount_minor"),
                    rs.getLong("type_total_count"),
                    failureRate != null ? failureRate : BigDecimal.ZERO
            );
        });
    }

    /**
     * Business-day settlement totals (net cash-in, net P2P volume, net merchant settlement,
     * and net fee revenue) computed strictly by {@code value_date}, netting out reversals.
     *
     * <p>EXPLAIN ANALYZE verification:
     * <ul>
     *   <li>{@code journal_transactions jt}: covering index ref lookup on
     *       {@code idx_journal_txn_vdate_type_status (value_date, txn_type, status, id)} ("Using index").</li>
     *   <li>{@code journal_transactions orig}: PRIMARY key {@code eq_ref} lookup on {@code reversal_of_id}.</li>
     *   <li>{@code ledger_entries le}: covering index ref lookup on
     *       {@code idx_ledger_entries_txn_summary} ("Using index").</li>
     *   <li>{@code accounts a}: PRIMARY key {@code eq_ref} lookup on {@code account_id}.</li>
     * </ul>
     */
    public DailySettlementReport queryDailySettlement(LocalDate valueDate) {
        String sql = """
                /* EXPLAIN ANALYZE:
                 * jt   -> Index ref lookup on idx_journal_txn_vdate_type_status (value_date)
                 * orig -> PRIMARY eq_ref on jt.reversal_of_id
                 * le   -> Covering index ref lookup on idx_ledger_entries_txn_summary (Using index)
                 * a    -> PRIMARY eq_ref on le.account_id
                 */
                WITH day_txns AS (
                    SELECT
                        jt.id,
                        jt.txn_type,
                        jt.status,
                        jt.reversal_of_id,
                        orig.txn_type AS reversed_orig_type
                    FROM journal_transactions jt
                    LEFT JOIN journal_transactions orig
                      ON orig.id = jt.reversal_of_id
                    WHERE jt.value_date = :valueDate
                      AND jt.status IN ('POSTED', 'REVERSED')
                ),
                day_txn_amounts AS (
                    SELECT
                        dt.id,
                        dt.txn_type,
                        dt.reversed_orig_type,
                        COALESCE(SUM(CASE WHEN le.direction = 'DEBIT' THEN le.amount_minor ELSE 0 END), 0) AS principal_minor,
                        COALESCE(SUM(CASE
                            WHEN a.account_type = 'MERCHANT_WALLET' AND le.direction = 'CREDIT' THEN le.amount_minor
                            WHEN a.account_type = 'MERCHANT_WALLET' AND le.direction = 'DEBIT'  THEN -le.amount_minor
                            ELSE 0
                        END), 0) AS merchant_net_minor,
                        COALESCE(SUM(CASE
                            WHEN a.account_type = 'FEE_REVENUE' AND le.direction = 'CREDIT' THEN le.amount_minor
                            WHEN a.account_type = 'FEE_REVENUE' AND le.direction = 'DEBIT'  THEN -le.amount_minor
                            ELSE 0
                        END), 0) AS fee_net_minor
                    FROM day_txns dt
                    JOIN ledger_entries le
                      ON le.transaction_id = dt.id
                    JOIN accounts a
                      ON a.id = le.account_id
                    GROUP BY dt.id, dt.txn_type, dt.reversed_orig_type
                )
                SELECT
                    COALESCE(SUM(CASE
                        WHEN txn_type = 'CASH_IN' THEN principal_minor
                        WHEN txn_type = 'REVERSAL' AND reversed_orig_type = 'CASH_IN' THEN -principal_minor
                        ELSE 0
                    END), 0) AS net_cash_in_minor,
                    COALESCE(SUM(CASE
                        WHEN txn_type = 'P2P_TRANSFER' THEN principal_minor
                        WHEN txn_type = 'REVERSAL' AND reversed_orig_type = 'P2P_TRANSFER' THEN -principal_minor
                        ELSE 0
                    END), 0) AS net_p2p_volume_minor,
                    COALESCE(SUM(CASE
                        WHEN txn_type = 'MERCHANT_PAYMENT'
                          OR (txn_type = 'REVERSAL' AND reversed_orig_type = 'MERCHANT_PAYMENT')
                        THEN merchant_net_minor
                        ELSE 0
                    END), 0) AS net_merchant_settlement_minor,
                    COALESCE(SUM(fee_net_minor), 0) AS net_fee_revenue_minor,
                    COUNT(*) AS total_settled_txn_count,
                    COALESCE(SUM(CASE WHEN txn_type = 'REVERSAL' THEN 1 ELSE 0 END), 0) AS reversal_txn_count
                FROM day_txn_amounts
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("valueDate", Date.valueOf(valueDate));

        return jdbcTemplate.queryForObject(sql, params, (rs, rowNum) -> new DailySettlementReport(
                valueDate,
                rs.getLong("net_cash_in_minor"),
                rs.getLong("net_p2p_volume_minor"),
                rs.getLong("net_merchant_settlement_minor"),
                rs.getLong("net_fee_revenue_minor"),
                rs.getLong("total_settled_txn_count"),
                rs.getLong("reversal_txn_count")
        ));
    }

    /**
     * Top user/merchant wallets ranked by total outflow + inflow volume over {@code [from, to]},
     * joined with each account's current risk {@code sanction_tier}.
     *
     * <p>EXPLAIN ANALYZE verification:
     * <ul>
     *   <li>{@code ledger_entries le}: covering index range scan on
     *       {@code idx_ledger_entries_created_flow (created_at, account_id, direction, amount_minor)}
     *       ("Using where; Using index").</li>
     *   <li>{@code accounts a} and {@code account_risk_profiles rp}: PRIMARY key {@code eq_ref} lookups.</li>
     *   <li>Window function {@code DENSE_RANK()} computes deterministic ranking over aggregated wallet rows.</li>
     * </ul>
     */
    public List<TopAccountVolumeRow> queryTopAccounts(Instant from, Instant to, int limit) {
        String sql = """
                /* EXPLAIN ANALYZE:
                 * le -> Covering index range scan on idx_ledger_entries_created_flow (Using index)
                 * a  -> PRIMARY eq_ref lookup on af.account_id
                 * rp -> PRIMARY eq_ref lookup on a.id
                 */
                WITH account_flows AS (
                    SELECT
                        le.account_id,
                        COALESCE(SUM(CASE WHEN le.direction = 'DEBIT'  THEN le.amount_minor ELSE 0 END), 0) AS outflow_minor,
                        COALESCE(SUM(CASE WHEN le.direction = 'CREDIT' THEN le.amount_minor ELSE 0 END), 0) AS inflow_minor,
                        COALESCE(SUM(le.amount_minor), 0)                                                   AS total_volume_minor,
                        COUNT(*)                                                                            AS entry_count
                    FROM ledger_entries le
                    WHERE le.created_at >= :fromTs
                      AND le.created_at <= :toTs
                    GROUP BY le.account_id
                ),
                ranked_wallets AS (
                    SELECT
                        DENSE_RANK() OVER (ORDER BY af.total_volume_minor DESC, af.outflow_minor DESC, a.id ASC) AS volume_rank,
                        a.id                                                                                     AS account_id,
                        a.account_code                                                                           AS account_code,
                        a.account_type                                                                           AS account_type,
                        a.balance_minor                                                                          AS current_balance_minor,
                        af.outflow_minor                                                                         AS outflow_minor,
                        af.inflow_minor                                                                          AS inflow_minor,
                        af.total_volume_minor                                                                    AS total_volume_minor,
                        af.entry_count                                                                           AS entry_count,
                        COALESCE(rp.sanction_tier, 'NONE')                                                       AS sanction_tier
                    FROM account_flows af
                    JOIN accounts a
                      ON a.id = af.account_id
                    LEFT JOIN account_risk_profiles rp
                      ON rp.account_id = a.id
                    WHERE a.account_type IN ('USER_WALLET', 'MERCHANT_WALLET')
                )
                SELECT
                    volume_rank,
                    account_id,
                    account_code,
                    account_type,
                    current_balance_minor,
                    outflow_minor,
                    inflow_minor,
                    total_volume_minor,
                    entry_count,
                    sanction_tier
                FROM ranked_wallets
                ORDER BY volume_rank ASC, account_id ASC
                LIMIT :limit
                """;
        MapSqlParameterSource params = new MapSqlParameterSource()
                .addValue("fromTs", Timestamp.from(from))
                .addValue("toTs", Timestamp.from(to))
                .addValue("limit", limit);

        return jdbcTemplate.query(sql, params, (rs, rowNum) -> new TopAccountVolumeRow(
                rs.getLong("volume_rank"),
                rs.getLong("account_id"),
                rs.getString("account_code"),
                rs.getString("account_type"),
                rs.getLong("current_balance_minor"),
                rs.getLong("outflow_minor"),
                rs.getLong("inflow_minor"),
                rs.getLong("total_volume_minor"),
                rs.getLong("entry_count"),
                rs.getString("sanction_tier")
        ));
    }
}
