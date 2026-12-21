package com.mfs.wallet.reconciliation;

import java.time.Instant;
import java.util.List;

public record ReconciliationSnapshot(
        Instant snapshotAt,
        GlobalZeroSumResult globalZeroSum,
        List<UnbalancedTransactionDiscrepancy> unbalancedTransactions,
        List<DriftedAccountDiscrepancy> driftedAccounts,
        List<NegativeWalletDiscrepancy> negativeWallets
) {
    public boolean isPassed() {
        return globalZeroSum.isBalanced()
                && unbalancedTransactions.isEmpty()
                && driftedAccounts.isEmpty()
                && negativeWallets.isEmpty();
    }

    public record GlobalZeroSumResult(
            long totalDebitsMinor,
            long totalCreditsMinor,
            long netSignedMinor
    ) {
        public boolean isBalanced() {
            return totalDebitsMinor == totalCreditsMinor && netSignedMinor == 0L;
        }
    }

    public record UnbalancedTransactionDiscrepancy(
            long transactionId,
            String referenceId,
            String txnType,
            String status,
            long legCount,
            long netSignedMinor
    ) {
    }

    public record DriftedAccountDiscrepancy(
            long accountId,
            String accountCode,
            long cachedBalanceMinor,
            long replayedBalanceMinor,
            long driftMinor
    ) {
    }

    public record NegativeWalletDiscrepancy(
            long accountId,
            String accountCode,
            long balanceMinor
    ) {
    }
}
