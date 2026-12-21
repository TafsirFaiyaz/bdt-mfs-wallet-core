package com.mfs.wallet.reconciliation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.config.LedgerProperties;
import com.mfs.wallet.domain.entity.ReconciliationRun;
import com.mfs.wallet.domain.enums.ReconciliationStatus;
import com.mfs.wallet.repository.ReconciliationRunRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Orchestrates three-level ledger reconciliation runs (scheduled daily + on-demand)
 * and persists immutable run results into {@code reconciliation_runs}.
 */
@Service
public class ReconciliationService {

    private static final Logger log = LoggerFactory.getLogger(ReconciliationService.class);

    private final ReconciliationSnapshotReader snapshotReader;
    private final ReconciliationRunRepository runRepository;
    private final LedgerProperties ledgerProperties;
    private final ObjectMapper objectMapper;

    public ReconciliationService(
            ReconciliationSnapshotReader snapshotReader,
            ReconciliationRunRepository runRepository,
            LedgerProperties ledgerProperties,
            ObjectMapper objectMapper
    ) {
        this.snapshotReader = snapshotReader;
        this.runRepository = runRepository;
        this.ledgerProperties = ledgerProperties;
        this.objectMapper = objectMapper;
    }

    public ReconciliationRun runReconciliation() {
        long startNanos = System.nanoTime();

        // Execute all 3 invariants inside a single consistent REPEATABLE_READ MVCC snapshot.
        ReconciliationSnapshot snapshot = snapshotReader.captureConsistentSnapshot();

        long durationMs = (System.nanoTime() - startNanos) / 1_000_000L;
        ReconciliationStatus status = snapshot.isPassed()
                ? ReconciliationStatus.PASSED
                : ReconciliationStatus.FAILED;

        ZoneId businessZone = ZoneId.of(ledgerProperties.getReconciliation().getZone());
        LocalDate runDate = LocalDate.now(businessZone);
        String discrepancyJson = serializeDiscrepancies(snapshot);

        ReconciliationRun run = new ReconciliationRun(
                runDate,
                snapshot.snapshotAt(),
                status,
                snapshot.globalZeroSum().totalDebitsMinor(),
                snapshot.globalZeroSum().totalCreditsMinor(),
                snapshot.unbalancedTransactions().size(),
                snapshot.driftedAccounts().size(),
                snapshot.negativeWallets().size(),
                discrepancyJson,
                durationMs
        );
        ReconciliationRun saved = runRepository.saveAndFlush(run);

        if (status == ReconciliationStatus.PASSED) {
            log.info(
                    "Reconciliation run #{} PASSED in {}ms (debits={} paisa, credits={} paisa)",
                    saved.getId(), durationMs, saved.getTotalDebitsMinor(), saved.getTotalCreditsMinor()
            );
        } else {
            log.error(
                    "Reconciliation run #{} FAILED in {}ms (debits={}, credits={}, unbalancedTxns={}, driftedAccounts={}, negativeWallets={})",
                    saved.getId(), durationMs, saved.getTotalDebitsMinor(), saved.getTotalCreditsMinor(),
                    saved.getUnbalancedTxnCount(), saved.getDriftedAccountCount(), saved.getNegativeWalletCount()
            );
        }
        return saved;
    }

    @Transactional(readOnly = true)
    public Page<ReconciliationRun> getRuns(int page, int size) {
        int safePage = Math.max(0, page);
        int safeSize = Math.min(200, Math.max(1, size));
        return runRepository.findAllByOrderByIdDesc(PageRequest.of(safePage, safeSize));
    }

    private String serializeDiscrepancies(ReconciliationSnapshot snapshot) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("globalZeroSumBalanced", snapshot.globalZeroSum().isBalanced());
        payload.put("globalNetSignedMinor", snapshot.globalZeroSum().netSignedMinor());
        payload.put("unbalancedTransactions", snapshot.unbalancedTransactions());
        payload.put("driftedAccounts", snapshot.driftedAccounts());
        payload.put("negativeWallets", snapshot.negativeWallets());
        try {
            return objectMapper.writeValueAsString(payload);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize reconciliation discrepancy details", ex);
        }
    }
}
