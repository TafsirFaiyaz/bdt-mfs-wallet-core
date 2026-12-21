package com.mfs.wallet.repository;

import com.mfs.wallet.domain.entity.IdempotencyKey;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Optional;

public interface IdempotencyKeyRepository extends JpaRepository<IdempotencyKey, Long> {

    Optional<IdempotencyKey> findByActorIdAndIdempotencyKey(Long actorId, String idempotencyKey);

    /**
     * Acquires an InnoDB record X-lock on the unique key (actor_id, idempotency_key)
     * under READ_COMMITTED so colliding duplicate requests serialize cleanly while
     * inspecting status, payload hash, and lease expiration.
     */
    @Query(
            value = """
                    SELECT ik.*
                    FROM idempotency_keys ik
                    WHERE ik.actor_id = :actorId
                      AND ik.idempotency_key = :idempotencyKey
                    FOR UPDATE
                    """,
            nativeQuery = true
    )
    Optional<IdempotencyKey> findByActorIdAndIdempotencyKeyForUpdate(
            @Param("actorId") Long actorId,
            @Param("idempotencyKey") String idempotencyKey
    );

    /**
     * Atomically transitions an IN_PROGRESS claim to COMPLETED inside the same MySQL
     * transaction as the double-entry ledger commit. The WHERE guard on status and
     * expectedLockedUntil prevents a GC-paused zombie worker whose lease was reclaimed
     * from overwriting a newer owner's state or committing a duplicate charge.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
            value = """
                    UPDATE idempotency_keys
                    SET status = 'COMPLETED',
                        response_status_code = :statusCode,
                        response_body = :responseBody,
                        transaction_id = :transactionId,
                        updated_at = UTC_TIMESTAMP(6)
                    WHERE id = :id
                      AND status = 'IN_PROGRESS'
                      AND locked_until = :expectedLockedUntil
                    """,
            nativeQuery = true
    )
    int markCompletedIfLeaseHeld(
            @Param("id") Long id,
            @Param("expectedLockedUntil") Instant expectedLockedUntil,
            @Param("statusCode") int statusCode,
            @Param("responseBody") String responseBody,
            @Param("transactionId") Long transactionId
    );

    /**
     * Records a non-recoverable business failure (e.g., InsufficientFundsException, fraud block)
     * so future retries replay the deterministic error response.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
            value = """
                    UPDATE idempotency_keys
                    SET status = 'FAILED_TERMINAL',
                        response_status_code = :statusCode,
                        response_body = :responseBody,
                        updated_at = UTC_TIMESTAMP(6)
                    WHERE id = :id
                      AND status = 'IN_PROGRESS'
                      AND locked_until = :expectedLockedUntil
                    """,
            nativeQuery = true
    )
    int markFailedTerminalIfLeaseHeld(
            @Param("id") Long id,
            @Param("expectedLockedUntil") Instant expectedLockedUntil,
            @Param("statusCode") int statusCode,
            @Param("responseBody") String responseBody
    );

    /**
     * Releases an IN_PROGRESS claim after a transient infrastructure failure so the client
     * can safely retry with the same Idempotency-Key.
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(
            value = """
                    DELETE FROM idempotency_keys
                    WHERE id = :id
                      AND status = 'IN_PROGRESS'
                      AND locked_until = :expectedLockedUntil
                    """,
            nativeQuery = true
    )
    int releaseClaimIfLeaseHeld(
            @Param("id") Long id,
            @Param("expectedLockedUntil") Instant expectedLockedUntil
    );

    /**
     * Deletes expired idempotency rows in small indexed batches (LIMIT :batchSize)
     * to prevent long-running InnoDB lock spikes and undo-log bloat.
     */
    @Modifying
    @Query(
            value = """
                    DELETE FROM idempotency_keys
                    WHERE expires_at < :cutoff
                    ORDER BY expires_at ASC
                    LIMIT :batchSize
                    """,
            nativeQuery = true
    )
    int deleteExpiredBatch(@Param("cutoff") Instant cutoff, @Param("batchSize") int batchSize);
}
