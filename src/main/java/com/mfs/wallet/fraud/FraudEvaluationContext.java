package com.mfs.wallet.fraud;

import com.mfs.wallet.domain.enums.TransactionType;

import java.time.Instant;

public record FraudEvaluationContext(
        Long senderAccountId,
        Long counterpartyAccountId,
        long amountMinor,
        TransactionType transactionType,
        String transactionRefId,
        TrustSnapshot currentTrust,
        Instant evaluatedAt
) {
}
