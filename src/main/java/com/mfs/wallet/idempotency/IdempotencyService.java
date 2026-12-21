package com.mfs.wallet.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.api.dto.ApiErrorResponse;
import com.mfs.wallet.config.LedgerProperties;
import com.mfs.wallet.exception.IdempotencyConflictException;
import com.mfs.wallet.exception.LedgerException;
import com.mfs.wallet.exception.TransientLockAcquisitionException;
import com.mfs.wallet.service.DeadlockRetryExecutor;
import com.mfs.wallet.service.PostedTransactionResult;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.sql.SQLException;
import java.time.Instant;
import java.util.Objects;
import java.util.function.Supplier;

/**
 * Stripe / Brandur two-phase idempotency orchestrator backed by MySQL 8.
 *
 * <ol>
 *   <li><b>Validate:</b> Enforces non-empty, &lt;= 128-char {@code Idempotency-Key} header.</li>
 *   <li><b>Phase 1 (Claim / Inspect):</b> Attempts atomic {@code INSERT} of {@code IN_PROGRESS}.
 *       On duplicate key ({@code SQLSTATE 23000}), locks the row ({@code FOR UPDATE}) to check
 *       canonical payload hash, replay finalized receipts, reject active in-flight calls with
 *       {@code 409 Conflict}, or recover expired leases.</li>
 *   <li><b>Phase 2 (Atomic Ledger + Finalize):</b> Executes the double-entry ledger transfer and
 *       marks {@code idempotency_keys = COMPLETED} in one MySQL {@code READ_COMMITTED} transaction,
 *       wrapped outside by {@link DeadlockRetryExecutor}.</li>
 *   <li><b>Error Classification:</b> Persists deterministic business errors as {@code FAILED_TERMINAL};
 *       deletes/releases the {@code IN_PROGRESS} lock on transient infrastructure errors so clients
 *       can safely retry with the same key.</li>
 * </ol>
 */
@Service
public class IdempotencyService {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyService.class);
    private static final String SQLSTATE_INTEGRITY_VIOLATION = "23000";
    private static final int MYSQL_ERR_DUP_ENTRY = 1062;
    private static final int MAX_CLAIM_RACE_ATTEMPTS = 3;

    private final IdempotencyStore idempotencyStore;
    private final IdempotencyPhase2Executor phase2Executor;
    private final RequestFingerprintService fingerprintService;
    private final DeadlockRetryExecutor deadlockRetryExecutor;
    private final LedgerProperties ledgerProperties;
    private final ObjectMapper objectMapper;

    public IdempotencyService(
            IdempotencyStore idempotencyStore,
            IdempotencyPhase2Executor phase2Executor,
            RequestFingerprintService fingerprintService,
            DeadlockRetryExecutor deadlockRetryExecutor,
            LedgerProperties ledgerProperties,
            ObjectMapper objectMapper
    ) {
        this.idempotencyStore = idempotencyStore;
        this.phase2Executor = phase2Executor;
        this.fingerprintService = fingerprintService;
        this.deadlockRetryExecutor = deadlockRetryExecutor;
        this.ledgerProperties = ledgerProperties;
        this.objectMapper = objectMapper;
    }

    public IdempotentExecutionResult execute(
            String rawIdempotencyKey,
            Long actorId,
            String httpMethod,
            String requestPath,
            Object requestPayload,
            Supplier<PostedTransactionResult> ledgerAction
    ) {
        String idempotencyKey = IdempotencyHeaders.validateAndNormalize(rawIdempotencyKey);
        Objects.requireNonNull(actorId, "actorId must not be null");

        String requestHash = fingerprintService.fingerprint(httpMethod, requestPath, requestPayload);
        LedgerProperties.Idempotency config = ledgerProperties.getIdempotency();

        // Phase 1: Claim or inspect/reclaim existing key
        IdempotencyClaimOutcome outcome = acquireOrInspectClaim(
                actorId,
                idempotencyKey,
                requestHash,
                config.getLeaseSeconds(),
                config.getTtlHours(),
                config.getRetryAfterSeconds()
        );

        if (outcome.type() == IdempotencyClaimOutcome.Type.REPLAY) {
            return new IdempotentExecutionResult(
                    outcome.replayStatusCode(),
                    outcome.replayBodyJson(),
                    true
            );
        }

        Long claimId = outcome.claimId();
        Instant expectedLockedUntil = outcome.lockedUntil();

        // Phase 2: Atomic ledger execution + idempotency finalization in ONE MySQL transaction
        try {
            return deadlockRetryExecutor.executeWithRetry("IDEMPOTENT_" + requestPath, () ->
                    phase2Executor.executeLedgerAndFinalize(
                            claimId,
                            expectedLockedUntil,
                            idempotencyKey,
                            HttpStatus.OK.value(),
                            config.getRetryAfterSeconds(),
                            ledgerAction
                    )
            );
        } catch (IdempotencyConflictException ex) {
            // Lease was lost/reclaimed by another worker; never overwrite or release the new owner's row.
            throw ex;
        } catch (LedgerException ex) {
            if (isTransientFailure(ex)) {
                safeReleaseClaim(claimId, expectedLockedUntil, idempotencyKey);
                throw ex;
            }
            // Non-recoverable business error (InsufficientFundsException, fraud block, etc.):
            // persist deterministically as FAILED_TERMINAL so retries return the exact same error.
            String errorJson = serializeErrorResponse(ex, requestPath);
            idempotencyStore.markFailedTerminal(
                    claimId,
                    expectedLockedUntil,
                    ex.getHttpStatus().value(),
                    errorJson
            );
            throw ex;
        } catch (RuntimeException ex) {
            // Transient DB drop / unexpected infrastructure error: release lock so client can retry safely.
            safeReleaseClaim(claimId, expectedLockedUntil, idempotencyKey);
            throw ex;
        }
    }

    private IdempotencyClaimOutcome acquireOrInspectClaim(
            Long actorId,
            String idempotencyKey,
            String requestHash,
            long leaseSeconds,
            long ttlHours,
            int retryAfterSeconds
    ) {
        for (int attempt = 1; attempt <= MAX_CLAIM_RACE_ATTEMPTS; attempt++) {
            try {
                return idempotencyStore.tryInsertClaim(actorId, idempotencyKey, requestHash, leaseSeconds, ttlHours);
            } catch (DataIntegrityViolationException ex) {
                if (!isDuplicateKeyViolation(ex)) {
                    throw ex;
                }
                IdempotencyClaimOutcome inspected = idempotencyStore.inspectOrReclaimExisting(
                        actorId,
                        idempotencyKey,
                        requestHash,
                        leaseSeconds,
                        retryAfterSeconds
                );
                if (inspected.type() != IdempotencyClaimOutcome.Type.RETRY_CLAIM) {
                    return inspected;
                }
                log.debug("Idempotency key vanished between INSERT and SELECT FOR UPDATE; retrying claim ({}/{})",
                        attempt, MAX_CLAIM_RACE_ATTEMPTS);
            }
        }
        throw new IllegalStateException(
                "Unable to acquire or inspect idempotency claim after " + MAX_CLAIM_RACE_ATTEMPTS + " attempts"
        );
    }

    private boolean isDuplicateKeyViolation(Throwable throwable) {
        if (throwable instanceof DuplicateKeyException) {
            return true;
        }
        Throwable cur = throwable;
        int depth = 0;
        while (cur != null && depth < 16) {
            if (cur instanceof SQLException sqlEx) {
                if (SQLSTATE_INTEGRITY_VIOLATION.equals(sqlEx.getSQLState())
                        || sqlEx.getErrorCode() == MYSQL_ERR_DUP_ENTRY) {
                    return true;
                }
            }
            String msg = cur.getMessage();
            if (msg != null && (msg.contains("uq_actor_idem_key") || msg.contains("Duplicate entry"))) {
                return true;
            }
            cur = cur.getCause();
            depth++;
        }
        return false;
    }

    private boolean isTransientFailure(LedgerException ex) {
        return ex instanceof TransientLockAcquisitionException;
    }

    private void safeReleaseClaim(Long claimId, Instant expectedLockedUntil, String idempotencyKey) {
        try {
            idempotencyStore.releaseClaim(claimId, expectedLockedUntil);
        } catch (RuntimeException releaseEx) {
            log.error(
                    "Failed to release IN_PROGRESS idempotency lock [claimId={}, key={}]; lease will expire at {}",
                    claimId, idempotencyKey, expectedLockedUntil, releaseEx
            );
        }
    }

    private String serializeErrorResponse(LedgerException ex, String requestPath) {
        ApiErrorResponse error = ApiErrorResponse.of(
                ex.getErrorCode(),
                ex.getMessage(),
                ex.getHttpStatus().value(),
                requestPath
        );
        try {
            return objectMapper.writeValueAsString(error);
        } catch (JsonProcessingException jsonEx) {
            throw new IllegalStateException("Failed to serialize ApiErrorResponse for FAILED_TERMINAL key", jsonEx);
        }
    }
}
