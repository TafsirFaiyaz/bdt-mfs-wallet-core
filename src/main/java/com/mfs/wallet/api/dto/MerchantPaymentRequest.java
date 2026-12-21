package com.mfs.wallet.api.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

public record MerchantPaymentRequest(
        @NotNull(message = "payerAccountId is required")
        @Positive(message = "payerAccountId must be positive")
        Long payerAccountId,

        @NotNull(message = "merchantAccountId is required")
        @Positive(message = "merchantAccountId must be positive")
        Long merchantAccountId,

        @NotNull(message = "amountMinor is required")
        @Positive(message = "amountMinor must be strictly positive (in paisa)")
        Long amountMinor,

        @PositiveOrZero(message = "feeMinor cannot be negative")
        Long feeMinor,

        @Size(max = 36, message = "referenceId must be a valid UUID string (max 36 chars)")
        String referenceId,

        @Size(max = 255, message = "description cannot exceed 255 characters")
        String description
) {
    public long resolvedFeeMinor() {
        return feeMinor != null ? feeMinor : 0L;
    }
}
