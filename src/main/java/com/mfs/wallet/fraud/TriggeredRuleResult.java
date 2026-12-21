package com.mfs.wallet.fraud;

import com.mfs.wallet.domain.enums.FraudAction;

public record TriggeredRuleResult(
        String ruleCode,
        FraudAction action,
        int riskWeight,
        long observedValue,
        long thresholdValue,
        String detail
) {
}
