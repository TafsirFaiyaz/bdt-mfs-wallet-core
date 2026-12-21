package com.mfs.wallet.api.dto;

import jakarta.validation.constraints.Size;

public record ReverseTransactionRequest(
        @Size(max = 255, message = "reason cannot exceed 255 characters")
        String reason
) {
}
