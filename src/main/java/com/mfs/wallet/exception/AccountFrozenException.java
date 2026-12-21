package com.mfs.wallet.exception;

import com.mfs.wallet.domain.enums.AccountStatus;
import org.springframework.http.HttpStatus;

public class AccountFrozenException extends LedgerException {

    private final Long accountId;
    private final AccountStatus status;

    public AccountFrozenException(Long accountId, AccountStatus status) {
        super(
                "ACCOUNT_NOT_ACTIVE",
                HttpStatus.UNPROCESSABLE_ENTITY,
                String.format("Account %d is not ACTIVE (current status=%s)", accountId, status)
        );
        this.accountId = accountId;
        this.status = status;
    }

    public Long getAccountId() {
        return accountId;
    }

    public AccountStatus getStatus() {
        return status;
    }
}
