package com.mfs.wallet.service;

import com.mfs.wallet.config.LedgerProperties;
import com.mfs.wallet.exception.InsufficientFundsException;
import com.mfs.wallet.exception.TransientLockAcquisitionException;
import org.junit.jupiter.api.Test;
import org.springframework.dao.DeadlockLoserDataAccessException;

import java.sql.SQLException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class DeadlockRetryExecutorTest {

    @Test
    void retriesOnMysqlDeadlockSqlState40001AndSucceeds() {
        LedgerProperties.Retry config = new LedgerProperties.Retry();
        config.setMaxAttempts(4);
        config.setInitialBackoffMs(10);
        config.setMaxBackoffMs(100);
        config.setMultiplier(2.0);

        List<Long> sleeps = new ArrayList<>();
        DeadlockRetryExecutor executor = new DeadlockRetryExecutor(config, sleeps::add);

        AtomicInteger attempts = new AtomicInteger();
        String result = executor.executeWithRetry("P2P_TRANSFER", () -> {
            if (attempts.incrementAndGet() < 3) {
                throw new RuntimeException(
                        "Deadlock found when trying to get lock",
                        new SQLException("Deadlock", "40001", 1213)
                );
            }
            return "POSTED";
        });

        assertThat(result).isEqualTo("POSTED");
        assertThat(attempts.get()).isEqualTo(3);
        assertThat(sleeps).hasSize(2);
    }

    @Test
    void retriesOnMysqlLockWaitTimeout1205UntilExhausted() {
        LedgerProperties.Retry config = new LedgerProperties.Retry();
        config.setMaxAttempts(3);
        config.setInitialBackoffMs(10);
        config.setMaxBackoffMs(50);
        config.setMultiplier(2.0);

        List<Long> sleeps = new ArrayList<>();
        DeadlockRetryExecutor executor = new DeadlockRetryExecutor(config, sleeps::add);

        AtomicInteger attempts = new AtomicInteger();
        assertThatThrownBy(() -> executor.executeWithRetry("P2P_TRANSFER", () -> {
            attempts.incrementAndGet();
            throw new RuntimeException(
                    "Lock wait timeout exceeded",
                    new SQLException("Lock wait timeout", "HY000", 1205)
            );
        }))
                .isInstanceOf(TransientLockAcquisitionException.class);

        assertThat(attempts.get()).isEqualTo(3);
        assertThat(sleeps).hasSize(2);
    }

    @Test
    void doesNotRetryDomainExceptions() {
        LedgerProperties.Retry config = new LedgerProperties.Retry();
        config.setMaxAttempts(4);

        List<Long> sleeps = new ArrayList<>();
        DeadlockRetryExecutor executor = new DeadlockRetryExecutor(config, sleeps::add);

        AtomicInteger attempts = new AtomicInteger();
        assertThatThrownBy(() -> executor.executeWithRetry("P2P_TRANSFER", () -> {
            attempts.incrementAndGet();
            throw new InsufficientFundsException(1L, 500L, 1000L);
        }))
                .isInstanceOf(InsufficientFundsException.class);

        assertThat(attempts.get()).isEqualTo(1);
        assertThat(sleeps).isEmpty();
    }

    @Test
    void recognizesSpringDeadlockLoserException() {
        DeadlockRetryExecutor executor = new DeadlockRetryExecutor(new LedgerProperties.Retry(), ms -> {});
        DeadlockLoserDataAccessException ex = new DeadlockLoserDataAccessException("deadlock", new SQLException());
        assertThat(executor.isRetryableLockFailure(ex)).isTrue();
    }
}
