package com.mfs.wallet.api.dto;

import com.mfs.wallet.domain.enums.AccountStatus;
import jakarta.validation.constraints.NotNull;

public record UpdateAccountStatusRequest(
        @NotNull(message = "status is required")
        AccountStatus status
) {
}
