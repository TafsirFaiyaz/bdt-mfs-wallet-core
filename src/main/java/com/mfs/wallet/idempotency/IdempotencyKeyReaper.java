package com.mfs.wallet.idempotency;

import com.mfs.wallet.config.LedgerProperties;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Instant;

/**
 * Scheduled background reaper that prunes expired {@code idempotency_keys} rows
 * ({@code expires_at < NOW()}) in bounded batches ({@code LIMIT 1000}) to avoid
 * InnoDB table-lock spikes and excessive undo-log growth.
 */
@Component
public class IdempotencyKeyReaper {

    private static final Logger log = LoggerFactory.getLogger(IdempotencyKeyReaper.class);

    private final IdempotencyStore idempotencyStore;
    private final LedgerProperties ledgerProperties;

    public IdempotencyKeyReaper(IdempotencyStore idempotencyStore, LedgerProperties ledgerProperties) {
        this.idempotencyStore = idempotencyStore;
        this.ledgerProperties = ledgerProperties;
    }

    @Scheduled(fixedDelayString = "${ledger.idempotency.reaper.fixed-delay-ms:60000}")
    public void scheduledReapExpiredKeys() {
        if (!ledgerProperties.getIdempotency().getReaper().isEnabled()) {
            return;
        }
        reapExpiredKeys(Instant.now());
    }

    public int reapExpiredKeys(Instant cutoff) {
        LedgerProperties.Reaper config = ledgerProperties.getIdempotency().getReaper();
        int batchSize = Math.max(1, config.getBatchSize());
        int maxBatches = Math.max(1, config.getMaxBatchesPerRun());

        int totalDeleted = 0;
        for (int batch = 0; batch < maxBatches; batch++) {
            int deleted = idempotencyStore.deleteExpiredBatch(cutoff, batchSize);
            totalDeleted += deleted;
            if (deleted < batchSize) {
                break;
            }
        }

        if (totalDeleted > 0) {
            log.info("IdempotencyKeyReaper deleted {} expired idempotency key(s) (batchSize={})",
                    totalDeleted, batchSize);
        }
        return totalDeleted;
    }
}
