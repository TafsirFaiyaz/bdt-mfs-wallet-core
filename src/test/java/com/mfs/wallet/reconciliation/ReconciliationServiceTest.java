package com.mfs.wallet.reconciliation;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import com.mfs.wallet.config.LedgerProperties;
import com.mfs.wallet.domain.entity.ReconciliationRun;
import com.mfs.wallet.domain.enums.ReconciliationStatus;
import com.mfs.wallet.reconciliation.ReconciliationSnapshot.DriftedAccountDiscrepancy;
import com.mfs.wallet.reconciliation.ReconciliationSnapshot.GlobalZeroSumResult;
import com.mfs.wallet.reconciliation.ReconciliationSnapshot.UnbalancedTransactionDiscrepancy;
import com.mfs.wallet.repository.ReconciliationRunRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class ReconciliationServiceTest {

    @Mock
    private ReconciliationSnapshotReader snapshotReader;
    @Mock
    private ReconciliationRunRepository runRepository;

    private ReconciliationService reconciliationService;

    @BeforeEach
    void setUp() {
        ObjectMapper objectMapper = new ObjectMapper().registerModule(new JavaTimeModule());
        reconciliationService = new ReconciliationService(
                snapshotReader,
                runRepository,
                new LedgerProperties(),
                objectMapper
        );
        when(runRepository.saveAndFlush(any(ReconciliationRun.class))).thenAnswer(inv -> inv.getArgument(0));
    }

    @Test
    void recordsPassedWhenAllThreeInvariantsHold() {
        ReconciliationSnapshot cleanSnapshot = new ReconciliationSnapshot(
                Instant.now(),
                new GlobalZeroSumResult(500_000L, 500_000L, 0L),
                List.of(),
                List.of(),
                List.of()
        );
        when(snapshotReader.captureConsistentSnapshot()).thenReturn(cleanSnapshot);

        ReconciliationRun run = reconciliationService.runReconciliation();

        assertThat(run.getStatus()).isEqualTo(ReconciliationStatus.PASSED);
        assertThat(run.getTotalDebitsMinor()).isEqualTo(500_000L);
        assertThat(run.getTotalCreditsMinor()).isEqualTo(500_000L);
        assertThat(run.getUnbalancedTxnCount()).isZero();
        assertThat(run.getDriftedAccountCount()).isZero();
        assertThat(run.getNegativeWalletCount()).isZero();
    }

    @Test
    void recordsFailedWithExactOffendingIdsWhenDriftOrUnbalancedTxnDetected() {
        ReconciliationSnapshot corrupted = new ReconciliationSnapshot(
                Instant.now(),
                new GlobalZeroSumResult(510_000L, 500_000L, 10_000L),
                List.of(new UnbalancedTransactionDiscrepancy(88L, "ref-88", "P2P_TRANSFER", "POSTED", 1L, 10_000L)),
                List.of(new DriftedAccountDiscrepancy(42L, "USER-42", 99_500L, 99_000L, 500L)),
                List.of()
        );
        when(snapshotReader.captureConsistentSnapshot()).thenReturn(corrupted);

        ReconciliationRun run = reconciliationService.runReconciliation();

        assertThat(run.getStatus()).isEqualTo(ReconciliationStatus.FAILED);
        assertThat(run.getUnbalancedTxnCount()).isEqualTo(1);
        assertThat(run.getDriftedAccountCount()).isEqualTo(1);
        assertThat(run.getDiscrepancyDetails()).contains("\"transactionId\":88");
        assertThat(run.getDiscrepancyDetails()).contains("\"accountId\":42");
        assertThat(run.getDiscrepancyDetails()).contains("\"driftMinor\":500");
    }
}
