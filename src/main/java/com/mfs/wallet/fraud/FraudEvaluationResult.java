package com.mfs.wallet.fraud;

import com.mfs.wallet.domain.enums.FraudDecision;

import java.util.List;

public record FraudEvaluationResult(
        FraudDecision decision,
        int totalRiskScore,
        List<TriggeredRuleResult> triggeredRules,
        TrustSnapshot trustAtDecision,
        TrustSnapshot updatedTrust
) {
}
