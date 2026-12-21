package com.mfs.wallet.idempotency;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mfs.wallet.api.dto.TransferRequest;
import com.mfs.wallet.config.LedgerProperties;
import com.mfs.wallet.exception.InsufficientFundsException;
import com.mfs.wallet.exception.TransientLockAcquisitionException;
import com.mfs.wallet.service.DeadlockRetryExecutor;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;

import java.sql.SQLException;
import java.time.Instant;
import java.time.temporal.ChronoUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class IdempotencyServiceTest {

    @Mock
    private IdempotencyStore idempotencyStore;
    @Mock
    private IdempotencyPhase2Executor phase2Executor;

    private IdempotencyService idempotencyService;
    private LedgerProperties properties;

    @BeforeEach
    void setUp() {
        properties = new LedgerProperties();
        ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        DeadlockRetryExecutor retryExecutor = new DeadlockRetryExecutor(properties);
        idempotencyService = new IdempotencyService(
                idempotencyStore,
                phase2Executor,
                new RequestFingerprintService(),
                retryExecutor,
                properties,
                objectMapper
        );
    }

    @Test
    void replaysStoredReceiptOnDuplicateKeyCollision() {
        TransferRequest req = new TransferRequest(1L, 2L, 10_000L, null, "p2p");
        DataIntegrityViolationException dupEx = new DataIntegrityViolationException(
                "Duplicate entry",
                new SQLException("Duplicate entry for key 'uq_actor_idem_key'", "23000", 1062)
        );

        when(idempotencyStore.tryInsertClaim(eq(1L), eq("idem-1"), anyString(), anyLong(), anyLong()))
                .thenThrow(dupEx);
        when(idempotencyStore.inspectOrReclaimExisting(eq(1L), eq("idem-1"), anyString(), anyLong(), anyInt()))
                .thenReturn(IdempotencyClaimOutcome.replay(200, "{\"id\":77}"));

        IdempotentExecutionResult result = idempotencyService.execute(
                "idem-1", 1L, "POST", "/api/v1/transfers", req, () -> null
        );

        assertThat(result.replayed()).isTrue();
        assertThat(result.statusCode()).isEqualTo(200);
        assertThat(result.responseBodyJson()).isEqualTo("{\"id\":77}");
        verify(phase2Executor, never()).executeLedgerAndFinalize(any(), any(), any(), anyInt(), anyInt(), any());
    }

    @Test
    void marksFailedTerminalOnNonRecoverableBusinessError() {
        TransferRequest req = new TransferRequest(1L, 2L, 10_000L, null, "p2p");
        Instant lease = Instant.now().plusSeconds(30).truncatedTo(ChronoUnit.SECONDS);

        when(idempotencyStore.tryInsertClaim(eq(1L), eq("idem-2"), anyString(), anyLong(), anyLong()))
                .thenReturn(IdempotencyClaimOutcome.claimed(5L, lease));
        when(phase2Executor.executeLedgerAndFinalize(eq(5L), eq(lease), eq("idem-2"), eq(200), anyInt(), any()))
                .thenThrow(new InsufficientFundsException(1L, 500L, 10_000L));

        assertThatThrownBy(() -> idempotencyService.execute(
                "idem-2", 1L, "POST", "/api/v1/transfers", req, () -> null
        )).isInstanceOf(InsufficientFundsException.class);

        verify(idempotencyStore).markFailedTerminal(eq(5L), eq(lease), eq(422), anyString());
        verify(idempotencyStore, never()).releaseClaim(anyLong(), any());
    }

    @Test
    void releasesInProgressLockOnTransientInfrastructureError() {
        TransferRequest req = new TransferRequest(1L, 2L, 10_000L, null, "p2p");
        Instant lease = Instant.now().plusSeconds(30).truncatedTo(ChronoUnit.SECONDS);

        when(idempotencyStore.tryInsertClaim(eq(1L), eq("idem-3"), anyString(), anyLong(), anyLong()))
                .thenReturn(IdempotencyClaimOutcome.claimed(6L, lease));
        when(phase2Executor.executeLedgerAndFinalize(eq(6L), eq(lease), eq("idem-3"), eq(200), anyInt(), any()))
                .thenThrow(new TransientLockAcquisitionException("lock timeout", new SQLException()));

        assertThatThrownBy(() -> idempotencyService.execute(
                "idem-3", 1L, "POST", "/api/v1/transfers", req, () -> null
        )).isInstanceOf(TransientLockAcquisitionException.class);

        verify(idempotencyStore).releaseClaim(6L, lease);
        verify(idempotencyStore, never()).markFailedTerminal(anyLong(), any(), anyInt(), anyString());
    }

    @Test
    void reaperDeletesExpiredKeysInSmallBatchesUntilPartialBatch() {
        properties.getIdempotency().getReaper().setBatchSize(1000);
        properties.getIdempotency().getReaper().setMaxBatchesPerRun(5);

        Instant cutoff = Instant.now();
        when(idempotencyStore.deleteExpiredBatch(cutoff, 1000))
                .thenReturn(1000)
                .thenReturn(1000)
                .thenReturn(245);

        IdempotencyKeyReaper reaper = new IdempotencyKeyReaper(idempotencyStore, properties);
        int deleted = reaper.reapExpiredKeys(cutoff);

        assertThat(deleted).isEqualTo(2245);
        verify(idempotencyStore, times(3)).deleteExpiredBatch(cutoff, 1000);
    }
}
