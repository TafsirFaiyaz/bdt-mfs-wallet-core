package com.mfs.wallet.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.api.dto.TransactionResponse;
import com.mfs.wallet.exception.IdempotencyConflictException;
import com.mfs.wallet.repository.IdempotencyKeyRepository;
import com.mfs.wallet.service.PostedTransactionResult;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.function.Supplier;

/**
 * Phase 2 atomic executor: runs the double-entry ledger transfer AND updates
 * {@code idempotency_keys} to {@code COMPLETED} inside the exact same MySQL
 * {@code READ_COMMITTED} transaction.
 *
 * <p>Because both writes commit atomically, a JVM crash can never commit a ledger
 * transfer without recording its idempotency receipt and {@code transaction_id}.
 */
@Component
public class IdempotencyPhase2Executor {

    private final IdempotencyKeyRepository idempotencyKeyRepository;
    private final ObjectMapper objectMapper;

    public IdempotencyPhase2Executor(
            IdempotencyKeyRepository idempotencyKeyRepository,
            ObjectMapper objectMapper
    ) {
        this.idempotencyKeyRepository = idempotencyKeyRepository;
        this.objectMapper = objectMapper;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public IdempotentExecutionResult executeLedgerAndFinalize(
            Long claimId,
            Instant expectedLockedUntil,
            String idempotencyKey,
            int successStatusCode,
            int retryAfterSeconds,
            Supplier<PostedTransactionResult> ledgerAction
    ) {
        // 1. Execute double-entry ledger posting (participates in THIS transaction via REQUIRED).
        PostedTransactionResult posted = ledgerAction.get();
        TransactionResponse responseDto = TransactionResponse.from(posted);
        String responseJson = serializeResponse(responseDto);

        // 2. Finalize idempotency_keys in the SAME transaction, fenced by our lease timestamp.
        int updatedRows = idempotencyKeyRepository.markCompletedIfLeaseHeld(
                claimId,
                expectedLockedUntil,
                successStatusCode,
                responseJson,
                posted.transaction().getId()
        );
        if (updatedRows != 1) {
            // Lease was lost/reclaimed while this worker paused: abort & roll back the ledger transfer.
            throw new IdempotencyConflictException(idempotencyKey, retryAfterSeconds);
        }

        return new IdempotentExecutionResult(successStatusCode, responseJson, false);
    }

    private String serializeResponse(TransactionResponse responseDto) {
        try {
            return objectMapper.writeValueAsString(responseDto);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize TransactionResponse for idempotency receipt", ex);
        }
    }
}
