package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

public class InsufficientFundsException extends LedgerException {

    private final Long accountId;
    private final long availableMinor;
    private final long requiredMinor;

    public InsufficientFundsException(Long accountId, long availableMinor, long requiredMinor) {
        super(
                "INSUFFICIENT_FUNDS",
                HttpStatus.UNPROCESSABLE_ENTITY,
                String.format(
                        "Account %d has insufficient balance: available=%d paisa, required=%d paisa",
                        accountId, availableMinor, requiredMinor
                )
        );
        this.accountId = accountId;
        this.availableMinor = availableMinor;
        this.requiredMinor = requiredMinor;
    }

    public Long getAccountId() {
        return accountId;
    }

    public long getAvailableMinor() {
        return availableMinor;
    }

    public long getRequiredMinor() {
        return requiredMinor;
    }
}
