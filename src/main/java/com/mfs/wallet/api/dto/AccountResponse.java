package com.mfs.wallet.api.dto;

import com.mfs.wallet.domain.entity.Account;
import com.mfs.wallet.domain.enums.AccountStatus;
import com.mfs.wallet.domain.enums.AccountType;

import java.time.Instant;

public record AccountResponse(
        Long id,
        String accountCode,
        AccountType accountType,
        String currency,
        long balanceMinor,
        long version,
        boolean allowNegative,
        AccountStatus status,
        Instant createdAt,
        Instant updatedAt
) {
    public static AccountResponse from(Account account) {
        return new AccountResponse(
                account.getId(),
                account.getAccountCode(),
                account.getAccountType(),
                account.getCurrency(),
                account.getBalanceMinor(),
                account.getVersion(),
                account.isAllowNegative(),
                account.getStatus(),
                account.getCreatedAt(),
                account.getUpdatedAt()
        );
    }
}
