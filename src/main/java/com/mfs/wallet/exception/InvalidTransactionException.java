package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

public class InvalidTransactionException extends LedgerException {

    public InvalidTransactionException(String message) {
        super("INVALID_TRANSACTION", HttpStatus.UNPROCESSABLE_ENTITY, message);
    }

    public InvalidTransactionException(String errorCode, String message) {
        super(errorCode, HttpStatus.UNPROCESSABLE_ENTITY, message);
    }
}
