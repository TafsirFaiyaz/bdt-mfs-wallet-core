package com.mfs.wallet.reconciliation;

import com.mfs.wallet.config.LedgerProperties;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

/**
 * Daily automated reconciliation job (default 02:00 Asia/Dhaka).
 */
@Component
public class ReconciliationScheduler {

    private final ReconciliationService reconciliationService;
    private final LedgerProperties ledgerProperties;

    public ReconciliationScheduler(
            ReconciliationService reconciliationService,
            LedgerProperties ledgerProperties
    ) {
        this.reconciliationService = reconciliationService;
        this.ledgerProperties = ledgerProperties;
    }

    @Scheduled(
            cron = "${ledger.reconciliation.cron:0 0 2 * * *}",
            zone = "${ledger.reconciliation.zone:Asia/Dhaka}"
    )
    public void runDailyReconciliation() {
        if (!ledgerProperties.getReconciliation().isEnabled()) {
            return;
        }
        reconciliationService.runReconciliation();
    }
}
