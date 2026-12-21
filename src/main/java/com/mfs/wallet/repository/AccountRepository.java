package com.mfs.wallet.repository;

import com.mfs.wallet.domain.entity.Account;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface AccountRepository extends JpaRepository<Account, Long> {

    Optional<Account> findByAccountCode(String accountCode);

    boolean existsByAccountCode(String accountCode);

    /**
     * Lightweight non-locking ID lookup used to assemble the full set of participating
     * account IDs (e.g., system float or fee revenue accounts) BEFORE issuing the single
     * deterministic sorted {@code FOR UPDATE} lock query.
     */
    @Query("SELECT a.id FROM Account a WHERE a.accountCode = :accountCode")
    Optional<Long> findIdByAccountCode(@Param("accountCode") String accountCode);

    /**
     * Deterministically acquires InnoDB exclusive (X) row locks on all participating
     * accounts in strictly ascending primary-key order within a single query.
     *
     * <p>Why {@code ORDER BY id ASC FOR UPDATE} combined with {@code READ_COMMITTED}:
     * <ol>
     *   <li><b>Circular-Wait Prevention (Deadlock-Free):</b> When opposing transfers
     *       (e.g., {@code A -> B} and {@code B -> A}) run concurrently, both transactions
     *       acquire row locks in identical ascending primary-key order ({@code min(A,B)}
     *       then {@code max(A,B)}). Imposing a global total order on lock acquisition makes
     *       cycles in InnoDB's wait-for graph impossible.</li>
     *   <li><b>Minimal Gap-Lock Contention:</b> Under MySQL's default {@code REPEATABLE_READ},
     *       InnoDB places next-key locks (record + gap locks) that can stall or deadlock
     *       concurrent transactions touching neighboring keys. Under {@code READ_COMMITTED},
     *       InnoDB suppresses gap locking for index lookups and acquires only clustered-index
     *       record X-locks on the exact matched primary keys.</li>
     *   <li><b>Current Read Guarantee:</b> {@code FOR UPDATE} always reads the latest
     *       committed row version in InnoDB rather than a stale MVCC snapshot, ensuring
     *       overdraft checks see exact post-commit balances.</li>
     * </ol>
     *
     * @param ids non-empty, deduplicated collection of account IDs sorted ascending
     * @return locked, managed {@link Account} entities ordered by {@code id ASC}
     */
    @Query(
            value = """
                    /* Deterministic ascending PK lock acquisition under READ_COMMITTED:
                     * 1) Prevents circular wait deadlocks on concurrent A->B and B->A transfers.
                     * 2) Avoids InnoDB next-key gap-lock contention (record-only X-locks on PRIMARY).
                     */
                    SELECT a.*
                    FROM accounts a
                    WHERE a.id IN (:ids)
                    ORDER BY a.id ASC
                    FOR UPDATE
                    """,
            nativeQuery = true
    )
    List<Account> findAllByIdInOrderByIdAscForUpdate(@Param("ids") Collection<Long> ids);
}
