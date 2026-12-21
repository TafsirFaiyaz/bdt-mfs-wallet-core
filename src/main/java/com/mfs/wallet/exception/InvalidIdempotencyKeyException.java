package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

public class InvalidIdempotencyKeyException extends LedgerException {

    public InvalidIdempotencyKeyException(String errorCode, String message) {
        super(errorCode, HttpStatus.BAD_REQUEST, message);
    }
}
