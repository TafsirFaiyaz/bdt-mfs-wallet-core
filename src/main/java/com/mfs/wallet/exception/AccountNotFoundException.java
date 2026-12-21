package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

public class AccountNotFoundException extends LedgerException {

    public AccountNotFoundException(Long accountId) {
        super("ACCOUNT_NOT_FOUND", HttpStatus.NOT_FOUND, String.format("Account not found: id=%d", accountId));
    }

    public AccountNotFoundException(String accountCode) {
        super("ACCOUNT_NOT_FOUND", HttpStatus.NOT_FOUND, String.format("Account not found: code=%s", accountCode));
    }
}
