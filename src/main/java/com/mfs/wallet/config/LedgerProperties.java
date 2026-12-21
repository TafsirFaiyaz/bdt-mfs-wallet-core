package com.mfs.wallet.config;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

@Component
@ConfigurationProperties(prefix = "ledger")
public class LedgerProperties {

    private SystemAccounts systemAccounts = new SystemAccounts();
    private Retry retry = new Retry();
    private Idempotency idempotency = new Idempotency();
    private Reconciliation reconciliation = new Reconciliation();

    public SystemAccounts getSystemAccounts() {
        return systemAccounts;
    }

    public void setSystemAccounts(SystemAccounts systemAccounts) {
        this.systemAccounts = systemAccounts;
    }

    public Retry getRetry() {
        return retry;
    }

    public void setRetry(Retry retry) {
        this.retry = retry;
    }

    public Idempotency getIdempotency() {
        return idempotency;
    }

    public void setIdempotency(Idempotency idempotency) {
        this.idempotency = idempotency;
    }

    public Reconciliation getReconciliation() {
        return reconciliation;
    }

    public void setReconciliation(Reconciliation reconciliation) {
        this.reconciliation = reconciliation;
    }

    public static class SystemAccounts {
        private String cashInFloatCode = "SYS_CASH_IN_FLOAT";
        private String feeRevenueCode = "SYS_FEE_REVENUE";

        public String getCashInFloatCode() {
            return cashInFloatCode;
        }

        public void setCashInFloatCode(String cashInFloatCode) {
            this.cashInFloatCode = cashInFloatCode;
        }

        public String getFeeRevenueCode() {
            return feeRevenueCode;
        }

        public void setFeeRevenueCode(String feeRevenueCode) {
            this.feeRevenueCode = feeRevenueCode;
        }
    }

    public static class Retry {
        private int maxAttempts = 4;
        private long initialBackoffMs = 15;
        private long maxBackoffMs = 250;
        private double multiplier = 2.0;

        public int getMaxAttempts() {
            return maxAttempts;
        }

        public void setMaxAttempts(int maxAttempts) {
            this.maxAttempts = maxAttempts;
        }

        public long getInitialBackoffMs() {
            return initialBackoffMs;
        }

        public void setInitialBackoffMs(long initialBackoffMs) {
            this.initialBackoffMs = initialBackoffMs;
        }

        public long getMaxBackoffMs() {
            return maxBackoffMs;
        }

        public void setMaxBackoffMs(long maxBackoffMs) {
            this.maxBackoffMs = maxBackoffMs;
        }

        public double getMultiplier() {
            return multiplier;
        }

        public void setMultiplier(double multiplier) {
            this.multiplier = multiplier;
        }
    }

    public static class Idempotency {
        private long leaseSeconds = 30;
        private long ttlHours = 24;
        private int retryAfterSeconds = 2;
        private Reaper reaper = new Reaper();

        public long getLeaseSeconds() {
            return leaseSeconds;
        }

        public void setLeaseSeconds(long leaseSeconds) {
            this.leaseSeconds = leaseSeconds;
        }

        public long getTtlHours() {
            return ttlHours;
        }

        public void setTtlHours(long ttlHours) {
            this.ttlHours = ttlHours;
        }

        public int getRetryAfterSeconds() {
            return retryAfterSeconds;
        }

        public void setRetryAfterSeconds(int retryAfterSeconds) {
            this.retryAfterSeconds = retryAfterSeconds;
        }

        public Reaper getReaper() {
            return reaper;
        }

        public void setReaper(Reaper reaper) {
            this.reaper = reaper;
        }
    }

    public static class Reaper {
        private boolean enabled = true;
        private long fixedDelayMs = 60_000;
        private int batchSize = 1000;
        private int maxBatchesPerRun = 10;

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public long getFixedDelayMs() {
            return fixedDelayMs;
        }

        public void setFixedDelayMs(long fixedDelayMs) {
            this.fixedDelayMs = fixedDelayMs;
        }

        public int getBatchSize() {
            return batchSize;
        }

        public void setBatchSize(int batchSize) {
            this.batchSize = batchSize;
        }

        public int getMaxBatchesPerRun() {
            return maxBatchesPerRun;
        }

        public void setMaxBatchesPerRun(int maxBatchesPerRun) {
            this.maxBatchesPerRun = maxBatchesPerRun;
        }
    }

    public static class Reconciliation {
        private boolean enabled = true;
        private String cron = "0 0 2 * * *";
        private String zone = "Asia/Dhaka";

        public boolean isEnabled() {
            return enabled;
        }

        public void setEnabled(boolean enabled) {
            this.enabled = enabled;
        }

        public String getCron() {
            return cron;
        }

        public void setCron(String cron) {
            this.cron = cron;
        }

        public String getZone() {
            return zone;
        }

        public void setZone(String zone) {
            this.zone = zone;
        }
    }
}
