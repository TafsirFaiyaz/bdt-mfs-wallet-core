package com.mfs.wallet.fraud.rules;

import com.mfs.wallet.domain.entity.FraudRuleConfig;
import com.mfs.wallet.fraud.FraudEvaluationContext;
import com.mfs.wallet.fraud.FraudRule;
import com.mfs.wallet.fraud.TriggeredRuleResult;
import com.mfs.wallet.repository.LedgerEntryRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;

/**
 * Flags or blocks when >= N outgoing transfers occur within M seconds (e.g., >= 5 in 60s).
 */
@Component
public class RapidBurstVelocityRule implements FraudRule {

    public static final String RULE_CODE = "RAPID_BURST_VELOCITY";

    private final LedgerEntryRepository ledgerEntryRepository;

    public RapidBurstVelocityRule(LedgerEntryRepository ledgerEntryRepository) {
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    @Override
    public String ruleCode() {
        return RULE_CODE;
    }

    @Override
    public Optional<TriggeredRuleResult> evaluate(FraudEvaluationContext context, FraudRuleConfig config) {
        int windowSeconds = config.getWindowSeconds() > 0 ? config.getWindowSeconds() : 60;
        Instant since = context.evaluatedAt().minusSeconds(windowSeconds);

        long priorCount = ledgerEntryRepository.countOutgoingDebitsSince(context.senderAccountId(), since);
        long observedCount = priorCount + 1L;
        long threshold = config.getThresholdValue();

        if (observedCount >= threshold) {
            String detail = String.format(
                    "Outgoing transfer burst %d in %ds reached threshold %d",
                    observedCount, windowSeconds, threshold
            );
            return Optional.of(new TriggeredRuleResult(
                    RULE_CODE,
                    config.getActionOnHit(),
                    config.getRiskWeight(),
                    observedCount,
                    threshold,
                    detail
            ));
        }
        return Optional.empty();
    }
}
