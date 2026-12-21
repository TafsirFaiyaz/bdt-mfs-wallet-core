package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

public class TransientLockAcquisitionException extends LedgerException {

    public TransientLockAcquisitionException(String message, Throwable cause) {
        super("LOCK_CONTENTION_RETRY_EXHAUSTED", HttpStatus.SERVICE_UNAVAILABLE, message, cause);
    }
}
