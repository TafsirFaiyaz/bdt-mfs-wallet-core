package com.mfs.wallet.fraud;

import com.mfs.wallet.domain.entity.FraudRuleConfig;

import java.util.Optional;

/**
 * Composable, stateless fraud/velocity rule evaluated against an outgoing transfer
 * using live tunable configuration from {@code fraud_rules_config}.
 */
public interface FraudRule {

    String ruleCode();

    Optional<TriggeredRuleResult> evaluate(FraudEvaluationContext context, FraudRuleConfig config);
}
