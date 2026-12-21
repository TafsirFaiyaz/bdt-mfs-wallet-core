package com.mfs.wallet.repository;

import com.mfs.wallet.domain.entity.JournalTransaction;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface JournalTransactionRepository extends JpaRepository<JournalTransaction, Long> {

    Optional<JournalTransaction> findByReferenceId(String referenceId);

    boolean existsByReversalOfId(Long reversalOfId);

    Optional<JournalTransaction> findByReversalOfId(Long reversalOfId);

    /**
     * Acquires a clustered-index record X-lock on an existing journal transaction row
     * during reversal processing, always called AFTER all participating accounts have
     * been locked in ascending ID order so lock hierarchy remains strictly acyclic.
     */
    @Query(
            value = """
                    /* Record-level X-lock under READ_COMMITTED on the original journal transaction.
                     * Always invoked after ascending account locks to preserve global lock hierarchy.
                     */
                    SELECT jt.*
                    FROM journal_transactions jt
                    WHERE jt.id = :id
                    FOR UPDATE
                    """,
            nativeQuery = true
    )
    Optional<JournalTransaction> findByIdForUpdate(@Param("id") Long id);
}
