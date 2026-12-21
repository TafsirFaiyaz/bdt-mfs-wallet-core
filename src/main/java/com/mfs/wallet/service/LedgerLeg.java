package com.mfs.wallet.service;

import com.mfs.wallet.domain.enums.EntryDirection;

import java.util.Objects;

public record LedgerLeg(
        Long accountId,
        EntryDirection direction,
        long amountMinor
) {
    public LedgerLeg {
        Objects.requireNonNull(accountId, "accountId must not be null");
        Objects.requireNonNull(direction, "direction must not be null");
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amountMinor must be strictly positive");
        }
    }
}
