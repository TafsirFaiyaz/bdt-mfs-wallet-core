package com.mfs.wallet.api.dto;

import com.mfs.wallet.domain.entity.AccountRiskProfile;
import com.mfs.wallet.domain.enums.SanctionTier;

import java.math.BigDecimal;
import java.time.Instant;

public record AccountRiskProfileResponse(
        Long accountId,
        BigDecimal belief,
        BigDecimal disbelief,
        BigDecimal uncertainty,
        SanctionTier sanctionTier,
        Instant sanctionUntil,
        Instant updatedAt
) {
    public static AccountRiskProfileResponse from(AccountRiskProfile profile) {
        return new AccountRiskProfileResponse(
                profile.getAccountId(),
                profile.getBelief(),
                profile.getDisbelief(),
                profile.getUncertainty(),
                profile.getSanctionTier(),
                profile.getSanctionUntil(),
                profile.getUpdatedAt()
        );
    }
}
