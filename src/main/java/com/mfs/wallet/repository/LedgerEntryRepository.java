package com.mfs.wallet.repository;

import com.mfs.wallet.domain.entity.LedgerEntry;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * Append-only repository for immutable {@link LedgerEntry} rows.
 * Intentionally omits all {@code delete*} and mutating query methods to mirror
 * the database-level immutability triggers.
 */
public interface LedgerEntryRepository extends Repository<LedgerEntry, Long> {

    LedgerEntry save(LedgerEntry entity);

    <S extends LedgerEntry> List<S> saveAll(Iterable<S> entities);

    List<LedgerEntry> findByTransactionIdOrderByIdAsc(Long transactionId);

    List<LedgerEntry> findByAccountIdOrderByIdDesc(Long accountId);

    @Query("SELECT COALESCE(SUM(e.signedAmountMinor), 0) FROM LedgerEntry e WHERE e.transactionId = :transactionId")
    long sumSignedAmountByTransactionId(@Param("transactionId") Long transactionId);

    @Query("SELECT COALESCE(SUM(e.signedAmountMinor), 0) FROM LedgerEntry e WHERE e.accountId = :accountId")
    long sumSignedAmountByAccountId(@Param("accountId") Long accountId);

    /**
     * Rolling outflow sum (paisa) backed by idx_ledger_entries_velocity (account_id, direction, created_at).
     */
    @Query(
            value = """
                    SELECT COALESCE(SUM(e.amount_minor), 0)
                    FROM ledger_entries e
                    WHERE e.account_id = :accountId
                      AND e.direction = 'DEBIT'
                      AND e.created_at >= :since
                    """,
            nativeQuery = true
    )
    long sumOutgoingDebitsSince(@Param("accountId") Long accountId, @Param("since") Instant since);

    /**
     * Rolling outgoing debit count backed by idx_ledger_entries_velocity.
     */
    @Query(
            value = """
                    SELECT COUNT(*)
                    FROM ledger_entries e
                    WHERE e.account_id = :accountId
                      AND e.direction = 'DEBIT'
                      AND e.created_at >= :since
                    """,
            nativeQuery = true
    )
    long countOutgoingDebitsSince(@Param("accountId") Long accountId, @Param("since") Instant since);

    /**
     * Rolling count of outgoing transfers falling within a structuring/smurfing amount band [minMinor, maxMinor].
     */
    @Query(
            value = """
                    SELECT COUNT(*)
                    FROM ledger_entries e
                    WHERE e.account_id = :accountId
                      AND e.direction = 'DEBIT'
                      AND e.created_at >= :since
                      AND e.amount_minor BETWEEN :minAmountMinor AND :maxAmountMinor
                    """,
            nativeQuery = true
    )
    long countOutgoingDebitsInBandSince(
            @Param("accountId") Long accountId,
            @Param("since") Instant since,
            @Param("minAmountMinor") long minAmountMinor,
            @Param("maxAmountMinor") long maxAmountMinor
    );

    /**
     * Trailing average outgoing transfer size (paisa) over the configured lookback window.
     */
    @Query(
            value = """
                    SELECT AVG(e.amount_minor)
                    FROM ledger_entries e
                    WHERE e.account_id = :accountId
                      AND e.direction = 'DEBIT'
                      AND e.created_at >= :since
                    """,
            nativeQuery = true
    )
    BigDecimal averageOutgoingDebitSince(@Param("accountId") Long accountId, @Param("since") Instant since);

    /**
     * Distinct recipient account IDs credited by outgoing transfers from {@code accountId}
     * within the rolling window {@code [since, now]} that were NOT previously credited before {@code since}.
     */
    @Query(
            value = """
                    SELECT DISTINCT c.account_id
                    FROM ledger_entries d
                    JOIN ledger_entries c
                      ON c.transaction_id = d.transaction_id
                     AND c.direction = 'CREDIT'
                     AND c.account_id <> d.account_id
                    WHERE d.account_id = :accountId
                      AND d.direction = 'DEBIT'
                      AND d.created_at >= :since
                      AND NOT EXISTS (
                          SELECT 1
                          FROM ledger_entries prev_d
                          JOIN ledger_entries prev_c
                            ON prev_c.transaction_id = prev_d.transaction_id
                           AND prev_c.direction = 'CREDIT'
                          WHERE prev_d.account_id = :accountId
                            AND prev_d.direction = 'DEBIT'
                            AND prev_d.created_at < :since
                            AND prev_c.account_id = c.account_id
                      )
                    """,
            nativeQuery = true
    )
    List<Long> findDistinctNewRecipientIdsSince(@Param("accountId") Long accountId, @Param("since") Instant since);

    /**
     * Checks whether {@code accountId} has ever sent funds to {@code counterpartyId} prior to {@code before}.
     */
    @Query(
            value = """
                    SELECT CASE WHEN EXISTS (
                        SELECT 1
                        FROM ledger_entries d
                        JOIN ledger_entries c
                          ON c.transaction_id = d.transaction_id
                         AND c.direction = 'CREDIT'
                        WHERE d.account_id = :accountId
                          AND d.direction = 'DEBIT'
                          AND d.created_at < :before
                          AND c.account_id = :counterpartyId
                    ) THEN 1 ELSE 0 END
                    """,
            nativeQuery = true
    )
    int hasPriorTransferToCounterpartyBefore(
            @Param("accountId") Long accountId,
            @Param("counterpartyId") Long counterpartyId,
            @Param("before") Instant before
    );
}
