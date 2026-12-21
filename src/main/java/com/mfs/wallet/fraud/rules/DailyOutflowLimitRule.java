package com.mfs.wallet.fraud.rules;

import com.mfs.wallet.domain.entity.FraudRuleConfig;
import com.mfs.wallet.domain.enums.SanctionTier;
import com.mfs.wallet.fraud.FraudEvaluationContext;
import com.mfs.wallet.fraud.FraudRule;
import com.mfs.wallet.fraud.TriggeredRuleResult;
import com.mfs.wallet.repository.LedgerEntryRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.Optional;

/**
 * Blocks outgoing transfers when the rolling 24h outflow plus the current transfer
 * exceeds the configured limit (automatically halved under {@code LIMIT_REDUCED}).
 */
@Component
public class DailyOutflowLimitRule implements FraudRule {

    public static final String RULE_CODE = "DAILY_OUTFLOW_LIMIT";

    private final LedgerEntryRepository ledgerEntryRepository;

    public DailyOutflowLimitRule(LedgerEntryRepository ledgerEntryRepository) {
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    @Override
    public String ruleCode() {
        return RULE_CODE;
    }

    @Override
    public Optional<TriggeredRuleResult> evaluate(FraudEvaluationContext context, FraudRuleConfig config) {
        int windowSeconds = config.getWindowSeconds() > 0 ? config.getWindowSeconds() : 86_400;
        Instant since = context.evaluatedAt().minusSeconds(windowSeconds);

        long rollingOutflow = ledgerEntryRepository.sumOutgoingDebitsSince(context.senderAccountId(), since);
        long projectedOutflow = Math.addExact(rollingOutflow, context.amountMinor());

        long baseLimit = config.getThresholdValue();
        boolean reduced = context.currentTrust().sanctionTier() == SanctionTier.LIMIT_REDUCED;
        long effectiveLimit = reduced ? Math.max(1L, baseLimit / 2L) : baseLimit;

        if (projectedOutflow > effectiveLimit) {
            String detail = String.format(
                    "Projected %ds outflow %d paisa exceeds %s limit of %d paisa",
                    windowSeconds,
                    projectedOutflow,
                    reduced ? "LIMIT_REDUCED (50%)" : "standard",
                    effectiveLimit
            );
            return Optional.of(new TriggeredRuleResult(
                    RULE_CODE,
                    config.getActionOnHit(),
                    config.getRiskWeight(),
                    projectedOutflow,
                    effectiveLimit,
                    detail
            ));
        }
        return Optional.empty();
    }
}
