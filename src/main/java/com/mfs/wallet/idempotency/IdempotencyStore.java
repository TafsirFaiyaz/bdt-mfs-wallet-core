package com.mfs.wallet.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.api.dto.TransactionResponse;
import com.mfs.wallet.domain.entity.IdempotencyKey;
import com.mfs.wallet.domain.entity.JournalTransaction;
import com.mfs.wallet.domain.entity.LedgerEntry;
import com.mfs.wallet.domain.enums.IdempotencyStatus;
import com.mfs.wallet.exception.IdempotencyConflictException;
import com.mfs.wallet.exception.IdempotencyPayloadMismatchException;
import com.mfs.wallet.repository.IdempotencyKeyRepository;
import com.mfs.wallet.repository.JournalTransactionRepository;
import com.mfs.wallet.repository.LedgerEntryRepository;
import com.mfs.wallet.service.PostedTransactionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Optional;

/**
 * Isolated {@code REQUIRES_NEW} persistence primitives for Stripe-style idempotency
 * Phase 1 (claim / inspect / crash-recovery lease reclaim) and Phase 3 (terminal failure
 * recording or transient lock release).
 */
@Component
public class IdempotencyStore {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyStore.class);

    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final JournalTransactionRepository journalTransactionRepository;
    private final LedgerEntryRepository ledgerEntryRepository;
    private final ObjectMapper objectMapper;

    public IdempotencyStore(
            IdempotencyKeyRepository idempotencyKeyRepository,
            JournalTransactionRepository journalTransactionRepository,
            LedgerEntryRepository ledgerEntryRepository,
            ObjectMapper objectMapper
    ) {
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.journalTransactionRepository = journalTransactionRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
        this.objectMapper = objectMapper;
    }

    /**
     * Phase 1a: Attempts to insert a fresh IN_PROGRESS idempotency record and commit immediately
     * so concurrent duplicates observe it without blocking behind ledger execution.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public IdempotencyClaimOutcome tryInsertClaim(
            Long actorId,
            String idempotencyKey,
            String requestHash,
            long leaseSeconds,
            long ttlHours
    ) {
        Instant now = Instant.now().truncatedTo(ChronoUnit.SECONDS);
        Instant lockedUntil = now.plusSeconds(Math.max(1L, leaseSeconds));
        Instant expiresAt = now.plus(Math.max(1L, ttlHours), ChronoUnit.HOURS);

        IdempotencyKey entity = new IdempotencyKey(
                actorId,
                idempotencyKey,
                requestHash,
                IdempotencyStatus.IN_PROGRESS,
                lockedUntil,
                expiresAt
        );
        entity = idempotencyKeyRepository.saveAndFlush(entity);
        return IdempotencyClaimOutcome.claimed(entity.getId(), lockedUntil);
    }

    /**
     * Phase 1b: Runs after a duplicate key collision (SQLSTATE 23000). Locks the existing
     * idempotency row (SELECT ... FOR UPDATE) and resolves payload mismatch, replay,
     * active in-flight conflict, or expired-lease crash recovery.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public IdempotencyClaimOutcome inspectOrReclaimExisting(
            Long actorId,
            String idempotencyKey,
            String requestHash,
            long leaseSeconds,
            int retryAfterSeconds
    ) {
        Optional<IdempotencyKey> optional = idempotencyKeyRepository
                .findByActorIdAndIdempotencyKeyForUpdate(actorId, idempotencyKey);

        if (optional.isEmpty()) {
            // Concurrent worker released a transient-error lock right before our SELECT.
            return IdempotencyClaimOutcome.retryClaim();
        }

        IdempotencyKey existing = optional.get();

        // 1. Payload fingerprint must match before exposing or reclaiming anything.
        if (!existing.getRequestHash().equals(requestHash)) {
            throw new IdempotencyPayloadMismatchException(idempotencyKey);
        }

        // 2. Deterministic replay for finalized keys (COMPLETED or FAILED_TERMINAL).
        if (existing.getStatus() == IdempotencyStatus.COMPLETED
                || existing.getStatus() == IdempotencyStatus.FAILED_TERMINAL) {
            int storedStatus = existing.getResponseStatusCode() != null
                    ? existing.getResponseStatusCode()
                    : HttpStatus.OK.value();
            return IdempotencyClaimOutcome.replay(storedStatus, existing.getResponseBody());
        }

        // 3. Row is IN_PROGRESS: check whether its crash-recovery lease is still active.
        Instant now = Instant.now();
        if (existing.getLockedUntil().isAfter(now)) {
            throw new IdempotencyConflictException(idempotencyKey, retryAfterSeconds);
        }

        // 4. Lease expired (locked_until <= NOW()): abandoned/crashed worker recovery.
        if (existing.getTransactionId() != null) {
            log.warn(
                    "Recovering expired idempotency key [actorId={}, key={}] with committed transaction_id={}",
                    actorId, idempotencyKey, existing.getTransactionId()
            );
            String recoveredJson = reconstructTransactionResponseJson(existing.getTransactionId());
            int statusCode = existing.getResponseStatusCode() != null
                    ? existing.getResponseStatusCode()
                    : HttpStatus.OK.value();
            existing.markCompleted(statusCode, recoveredJson, existing.getTransactionId());
            idempotencyKeyRepository.saveAndFlush(existing);
            return IdempotencyClaimOutcome.replay(statusCode, recoveredJson);
        }

        // No ledger transaction committed; safely reclaim the lease with a strictly newer fencing timestamp.
        Instant newLockedUntil = now.plusSeconds(Math.max(1L, leaseSeconds)).truncatedTo(ChronoUnit.SECONDS);
        if (!newLockedUntil.isAfter(existing.getLockedUntil())) {
            newLockedUntil = existing.getLockedUntil().plusSeconds(1);
        }
        log.warn(
                "Reclaiming expired idempotency lease [id={}, actorId={}, key={}, oldLockedUntil={}, newLockedUntil={}]",
                existing.getId(), actorId, idempotencyKey, existing.getLockedUntil(), newLockedUntil
        );
        existing.reclaimLease(newLockedUntil);
        idempotencyKeyRepository.saveAndFlush(existing);
        return IdempotencyClaimOutcome.claimed(existing.getId(), newLockedUntil);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public void markFailedTerminal(Long claimId, Instant expectedLockedUntil, int statusCode, String errorJson) {
        idempotencyKeyRepository.markFailedTerminalIfLeaseHeld(claimId, expectedLockedUntil, statusCode, errorJson);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public void releaseClaim(Long claimId, Instant expectedLockedUntil) {
        idempotencyKeyRepository.releaseClaimIfLeaseHeld(claimId, expectedLockedUntil);
    }

    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public int deleteExpiredBatch(Instant cutoff, int batchSize) {
        return idempotencyKeyRepository.deleteExpiredBatch(cutoff, batchSize);
    }

    private String reconstructTransactionResponseJson(Long transactionId) {
        JournalTransaction txn = journalTransactionRepository.findById(transactionId)
                .orElseThrow(() -> new IllegalStateException(
                        "Idempotency key references missing journal_transaction id=" + transactionId
                ));
        List<LedgerEntry> entries = ledgerEntryRepository.findByTransactionIdOrderByIdAsc(transactionId);
        TransactionResponse response = TransactionResponse.from(new PostedTransactionResult(txn, entries));
        try {
            return objectMapper.writeValueAsString(response);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize recovered TransactionResponse", ex);
        }
    }
}
