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
 * Anti-structuring / smurfing detector: flags when >= 3 outgoing transfers within
 * the configured window (default 10 minutes) each fall within 80%–99% of the
 * single-transaction reporting threshold ({@code config.thresholdValue}).
 */
@Component
public class StructuringSmurfingRule implements FraudRule {

    public static final String RULE_CODE = "STRUCTURING_SMURFING_CHECK";
    public static final long MIN_BAND_PERCENT = 80L;
    public static final long MAX_BAND_PERCENT = 99L;
    public static final long TRIGGER_COUNT = 3L;

    private final LedgerEntryRepository ledgerEntryRepository;

    public StructuringSmurfingRule(LedgerEntryRepository ledgerEntryRepository) {
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    @Override
    public String ruleCode() {
        return RULE_CODE;
    }

    @Override
    public Optional<TriggeredRuleResult> evaluate(FraudEvaluationContext context, FraudRuleConfig config) {
        long reportingThreshold = config.getThresholdValue();
        long minBand = (reportingThreshold * MIN_BAND_PERCENT) / 100L;
        long maxBand = (reportingThreshold * MAX_BAND_PERCENT) / 100L;

        // Only evaluate structuring pattern when the current transfer falls inside [80%, 99%] of threshold.
        if (context.amountMinor() < minBand || context.amountMinor() > maxBand) {
            return Optional.empty();
        }

        int windowSeconds = config.getWindowSeconds() > 0 ? config.getWindowSeconds() : 600;
        Instant since = context.evaluatedAt().minusSeconds(windowSeconds);

        long priorInBand = ledgerEntryRepository.countOutgoingDebitsInBandSince(
                context.senderAccountId(), since, minBand, maxBand
        );
        long observedCount = priorInBand + 1L;

        if (observedCount >= TRIGGER_COUNT) {
            String detail = String.format(
                    "Detected %d transfers in %ds within 80%%-99%% band [%d..%d] of reporting threshold %d",
                    observedCount, windowSeconds, minBand, maxBand, reportingThreshold
            );
            return Optional.of(new TriggeredRuleResult(
                    RULE_CODE,
                    config.getActionOnHit(),
                    config.getRiskWeight(),
                    observedCount,
                    TRIGGER_COUNT,
                    detail
            ));
        }
        return Optional.empty();
    }
}
