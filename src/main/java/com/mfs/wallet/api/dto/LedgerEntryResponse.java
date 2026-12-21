package com.mfs.wallet.api.dto;

import com.mfs.wallet.domain.entity.LedgerEntry;
import com.mfs.wallet.domain.enums.EntryDirection;

import java.time.Instant;

public record LedgerEntryResponse(
        Long id,
        Long transactionId,
        Long accountId,
        EntryDirection direction,
        long amountMinor,
        long signedAmountMinor,
        long balanceAfterMinor,
        Instant createdAt
) {
    public static LedgerEntryResponse from(LedgerEntry entry) {
        return new LedgerEntryResponse(
                entry.getId(),
                entry.getTransactionId(),
                entry.getAccountId(),
                entry.getDirection(),
                entry.getAmountMinor(),
                entry.getSignedAmountMinor(),
                entry.getBalanceAfterMinor(),
                entry.getCreatedAt()
        );
    }
}
