package com.mfs.wallet.api.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record TransferRequest(
        @NotNull(message = "fromAccountId is required")
        @Positive(message = "fromAccountId must be positive")
        Long fromAccountId,

        @NotNull(message = "toAccountId is required")
        @Positive(message = "toAccountId must be positive")
        Long toAccountId,

        @NotNull(message = "amountMinor is required")
        @Positive(message = "amountMinor must be strictly positive (in paisa)")
        Long amountMinor,

        @Size(max = 36, message = "referenceId must be a valid UUID string (max 36 chars)")
        String referenceId,

        @Size(max = 255, message = "description cannot exceed 255 characters")
        String description
) {
}
