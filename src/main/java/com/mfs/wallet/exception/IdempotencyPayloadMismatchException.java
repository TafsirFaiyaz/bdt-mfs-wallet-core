package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

public class IdempotencyPayloadMismatchException extends LedgerException {

    public IdempotencyPayloadMismatchException(String idempotencyKey) {
        super(
                "IDEMPOTENCY_KEY_PAYLOAD_MISMATCH",
                HttpStatus.UNPROCESSABLE_ENTITY,
                String.format(
                        "Idempotency-Key '%s' was already used with a different request payload or endpoint",
                        idempotencyKey
                )
        );
    }
}
