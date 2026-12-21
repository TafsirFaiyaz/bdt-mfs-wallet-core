package com.mfs.wallet.reconciliation;

import com.mfs.wallet.repository.ReconciliationRepository;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;

/**
 * Executes all three reconciliation checks inside a single InnoDB MVCC
 * {@code READ ONLY + REPEATABLE_READ} transaction so concurrent live
 * {@code READ_COMMITTED} transfers are never blocked and cannot skew
 * cross-check consistency.
 */
@Component
public class ReconciliationSnapshotReader {

    private final ReconciliationRepository reconciliationRepository;

    public ReconciliationSnapshotReader(ReconciliationRepository reconciliationRepository) {
        this.reconciliationRepository = reconciliationRepository;
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ReconciliationSnapshot captureConsistentSnapshot() {
        Instant snapshotAt = Instant.now();
        ReconciliationSnapshot.GlobalZeroSumResult globalZeroSum = reconciliationRepository.checkGlobalZeroSum();
        List<ReconciliationSnapshot.UnbalancedTransactionDiscrepancy> unbalancedTxns =
                reconciliationRepository.findUnbalancedTransactions();
        List<ReconciliationSnapshot.DriftedAccountDiscrepancy> driftedAccounts =
                reconciliationRepository.findDriftedAccounts();
        List<ReconciliationSnapshot.NegativeWalletDiscrepancy> negativeWallets =
                reconciliationRepository.findNegativeNonFloatWallets();

        return new ReconciliationSnapshot(
                snapshotAt,
                globalZeroSum,
                unbalancedTxns,
                driftedAccounts,
                negativeWallets
        );
    }
}
