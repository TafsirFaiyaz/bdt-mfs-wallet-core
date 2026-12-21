package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

public class IdempotencyConflictException extends LedgerException {

    private final int retryAfterSeconds;

    public IdempotencyConflictException(String idempotencyKey, int retryAfterSeconds) {
        super(
                "REQUEST_IN_FLIGHT",
                HttpStatus.CONFLICT,
                String.format(
                        "A request with Idempotency-Key '%s' is currently in progress; retry shortly",
                        idempotencyKey
                )
        );
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public int getRetryAfterSeconds() {
        return retryAfterSeconds;
    }
}
