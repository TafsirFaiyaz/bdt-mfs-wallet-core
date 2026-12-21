package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

public class TransactionNotFoundException extends LedgerException {

    public TransactionNotFoundException(Long transactionId) {
        super(
                "TRANSACTION_NOT_FOUND",
                HttpStatus.NOT_FOUND,
                String.format("Journal transaction not found: id=%d", transactionId)
        );
    }
}
