package com.mfs.wallet.exception;

import org.springframework.http.HttpStatus;

public class SelfTransferException extends LedgerException {

    private final Long accountId;

    public SelfTransferException(Long accountId) {
        super(
                "SELF_TRANSFER_NOT_ALLOWED",
                HttpStatus.UNPROCESSABLE_ENTITY,
                String.format("Sender and receiver account cannot be the same (accountId=%d)", accountId)
        );
        this.accountId = accountId;
    }

    public Long getAccountId() {
        return accountId;
    }
}
