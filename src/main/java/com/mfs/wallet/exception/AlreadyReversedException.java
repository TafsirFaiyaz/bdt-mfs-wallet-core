package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

public class AlreadyReversedException extends LedgerException {

    private final Long transactionId;

    public AlreadyReversedException(Long transactionId) {
        super(
                "TRANSACTION_ALREADY_REVERSED",
                HttpStatus.CONFLICT,
                String.format("Transaction %d has already been reversed", transactionId)
        );
        this.transactionId = transactionId;
    }

    public AlreadyReversedException(Long transactionId, Throwable cause) {
        super(
                "TRANSACTION_ALREADY_REVERSED",
                HttpStatus.CONFLICT,
                String.format("Transaction %d has already been reversed", transactionId),
                cause
        );
        this.transactionId = transactionId;
    }

    public Long getTransactionId() {
        return transactionId;
    }
}
