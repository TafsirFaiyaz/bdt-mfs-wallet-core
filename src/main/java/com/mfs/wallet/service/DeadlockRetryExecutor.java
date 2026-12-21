package com.mfs.wallet.service;

import com.mfs.wallet.config.LedgerProperties;
import com.mfs.wallet.exception.TransientLockAcquisitionException;
import jakarta.persistence.LockTimeoutException;
import jakarta.persistence.PessimisticLockException;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.CannotAcquireLockException;
import org.springframework.dao.DeadlockLoserDataAccessException;
import org.springframework.dao.PessimisticLockingFailureException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionSynchronizationManager;

import java.sql.SQLException;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.Supplier;

/**
 * Bounded exponential-backoff retry executor specifically targeting transient MySQL InnoDB
 * concurrency faults:
 * <ul>
 *   <li>Deadlock victim rollback: {@code SQLSTATE 40001} / vendor error {@code 1213}</li>
 *   <li>Lock wait timeout: vendor error {@code 1205}</li>
 *   <li>Spring/JPA pessimistic locking &amp; deadlock exceptions</li>
 * </ul>
 *
 * <p>CRITICAL: This executor MUST run <em>outside</em> {@code @Transactional} boundaries so that
 * every retry executes in a fresh JDBC transaction and clean Hibernate PersistenceContext.
 */
@Component
public class DeadlockRetryExecutor {

    private static final Logger log = LoggerFactory.getLogger(DeadlockRetryExecutor.class);

    public static final String SQLSTATE_SERIALIZATION_FAILURE = "40001";
    public static final int MYSQL_ERR_DEADLOCK = 1213;
    public static final int MYSQL_ERR_LOCK_WAIT_TIMEOUT = 1205;

    @FunctionalInterface
    interface Sleeper {
        void sleep(long millis) throws InterruptedException;
    }

    private final LedgerProperties.Retry retryConfig;
    private final Sleeper sleeper;

    @Autowired
    public DeadlockRetryExecutor(LedgerProperties ledgerProperties) {
        this(ledgerProperties.getRetry(), Thread::sleep);
    }

    DeadlockRetryExecutor(LedgerProperties.Retry retryConfig, Sleeper sleeper) {
        this.retryConfig = retryConfig;
        this.sleeper = sleeper;
    }

    public <T> T executeWithRetry(String operationName, Supplier<T> action) {
        // Never swallow/retry inside an already-open transaction (e.g., when composed inside
        // IdempotencyPhase2Executor's atomic transaction); let the outermost retry boundary handle it.
        if (TransactionSynchronizationManager.isActualTransactionActive()) {
            return action.get();
        }
        int maxAttempts = Math.max(1, retryConfig.getMaxAttempts());
        Throwable lastFailure = null;

        for (int attempt = 1; attempt <= maxAttempts; attempt++) {
            try {
                return action.get();
            } catch (RuntimeException ex) {
                if (!isRetryableLockFailure(ex)) {
                    throw ex;
                }
                lastFailure = ex;
                if (attempt >= maxAttempts) {
                    log.error(
                            "Operation [{}] exhausted {} retries due to transient MySQL lock contention",
                            operationName, maxAttempts, ex
                    );
                    break;
                }

                long sleepMs = computeBackoffWithJitterMs(attempt);
                log.warn(
                        "Transient MySQL lock contention during [{}] (attempt {}/{}). Retrying in {} ms: {}",
                        operationName, attempt, maxAttempts, sleepMs, ex.getMessage()
                );
                sleepUninterruptiblyOrAbort(sleepMs, operationName, ex);
            }
        }

        throw new TransientLockAcquisitionException(
                String.format(
                        "Operation [%s] failed after %d attempts due to transient database lock contention",
                        operationName, maxAttempts
                ),
                lastFailure
        );
    }

    public boolean isRetryableLockFailure(Throwable throwable) {
        Throwable current = throwable;
        int depth = 0;
        while (current != null && depth < 16) {
            if (current instanceof DeadlockLoserDataAccessException
                    || current instanceof CannotAcquireLockException
                    || current instanceof PessimisticLockingFailureException
                    || current instanceof PessimisticLockException
                    || current instanceof LockTimeoutException) {
                return true;
            }
            if (current instanceof SQLException sqlEx) {
                String sqlState = sqlEx.getSQLState();
                int errorCode = sqlEx.getErrorCode();
                if (SQLSTATE_SERIALIZATION_FAILURE.equals(sqlState)
                        || errorCode == MYSQL_ERR_DEADLOCK
                        || errorCode == MYSQL_ERR_LOCK_WAIT_TIMEOUT) {
                    return true;
                }
            }
            current = current.getCause();
            depth++;
        }
        return false;
    }

    private long computeBackoffWithJitterMs(int attempt) {
        double rawDelay = retryConfig.getInitialBackoffMs()
                * Math.pow(retryConfig.getMultiplier(), attempt - 1);
        long cappedDelay = Math.min(retryConfig.getMaxBackoffMs(), Math.max(1L, Math.round(rawDelay)));
        // Equal jitter: [cappedDelay/2, cappedDelay] to desynchronize contending threads
        long half = cappedDelay / 2;
        long jitter = half > 0 ? ThreadLocalRandom.current().nextLong(half + 1) : 0L;
        return Math.max(1L, half + jitter);
    }

    private void sleepUninterruptiblyOrAbort(long sleepMs, String operationName, Throwable cause) {
        try {
            sleeper.sleep(sleepMs);
        } catch (InterruptedException ie) {
            Thread.currentThread().interrupt();
            throw new TransientLockAcquisitionException(
                    "Retry backoff interrupted during [" + operationName + "]",
                    cause
            );
        }
    }
}
