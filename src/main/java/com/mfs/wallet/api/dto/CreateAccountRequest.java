package com.mfs.wallet.api.dto;

import com.mfs.wallet.domain.enums.AccountType;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

public record CreateAccountRequest(
        @NotBlank(message = "accountCode is required")
        @Size(max = 64, message = "accountCode cannot exceed 64 characters")
        String accountCode,

        @NotNull(message = "accountType is required")
        AccountType accountType
) {
}
