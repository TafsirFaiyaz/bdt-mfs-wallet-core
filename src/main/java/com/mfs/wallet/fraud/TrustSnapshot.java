package com.mfs.wallet.fraud;

import com.mfs.wallet.domain.entity.AccountRiskProfile;
import com.mfs.wallet.domain.enums.SanctionTier;

import java.math.BigDecimal;
import java.time.Instant;

public record TrustSnapshot(
        BigDecimal belief,
        BigDecimal disbelief,
        BigDecimal uncertainty,
        SanctionTier sanctionTier,
        Instant sanctionUntil
) {
    public static TrustSnapshot from(AccountRiskProfile profile) {
        return new TrustSnapshot(
                profile.getBelief(),
                profile.getDisbelief(),
                profile.getUncertainty(),
                profile.getSanctionTier(),
                profile.getSanctionUntil()
        );
    }
}
