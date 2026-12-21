package com.mfs.wallet.api.dto;

import java.math.BigDecimal;

public record TransactionSummaryRow(
        String txnType,
        String status,
        long txnCount,
        long grossAmountMinor,
        long avgAmountMinor,
        long typeTotalCount,
        BigDecimal typeFailureRatePct
) {
}
