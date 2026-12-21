package com.mfs.wallet.api.dto;

import com.mfs.wallet.domain.entity.JournalTransaction;
import com.mfs.wallet.domain.enums.TransactionStatus;
import com.mfs.wallet.domain.enums.TransactionType;
import com.mfs.wallet.service.PostedTransactionResult;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

public record TransactionResponse(
        Long id,
        String referenceId,
        TransactionType txnType,
        TransactionStatus status,
        Long reversalOfId,
        String description,
        LocalDate valueDate,
        Instant createdAt,
        List<LedgerEntryResponse> entries
) {
    public static TransactionResponse from(PostedTransactionResult result) {
        JournalTransaction txn = result.transaction();
        List<LedgerEntryResponse> entryResponses = result.entries().stream()
                .map(LedgerEntryResponse::from)
                .toList();
        return new TransactionResponse(
                txn.getId(),
                txn.getReferenceId(),
                txn.getTxnType(),
                txn.getStatus(),
                txn.getReversalOfId(),
                txn.getDescription(),
                txn.getValueDate(),
                txn.getCreatedAt(),
                entryResponses
        );
    }
}
