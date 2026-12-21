package com.mfs.wallet.service;

import com.mfs.wallet.domain.entity.JournalTransaction;
import com.mfs.wallet.domain.entity.LedgerEntry;

import java.util.List;

public record PostedTransactionResult(
        JournalTransaction transaction,
        List<LedgerEntry> entries
) {
}
