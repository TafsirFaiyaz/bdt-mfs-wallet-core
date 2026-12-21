package com.mfs.wallet.fraud.rules;

import com.mfs.wallet.domain.entity.FraudRuleConfig;
import com.mfs.wallet.fraud.FraudEvaluationContext;
import com.mfs.wallet.fraud.FraudRule;
import com.mfs.wallet.fraud.TriggeredRuleResult;
import com.mfs.wallet.repository.LedgerEntryRepository;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;
import java.util.Optional;

/**
 * Flags outgoing transfers exceeding N-times (default 5x) the account's trailing
 * 30-day average transfer size, activated only once the account has sufficient
 * behavioral history ({@code uncertainty < 0.5000}).
 */
@Component
public class HighAmountAnomalyRule implements FraudRule {

    public static final String RULE_CODE = "HIGH_AMOUNT_ANOMALY";
    private static final BigDecimal MAX_UNCERTAINTY_FOR_BASELINE = new BigDecimal("0.5000");

    private final LedgerEntryRepository ledgerEntryRepository;

    public HighAmountAnomalyRule(LedgerEntryRepository ledgerEntryRepository) {
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    @Override
    public String ruleCode() {
        return RULE_CODE;
    }

    @Override
    public Optional<TriggeredRuleResult> evaluate(FraudEvaluationContext context, FraudRuleConfig config) {
        if (context.currentTrust().uncertainty().compareTo(MAX_UNCERTAINTY_FOR_BASELINE) >= 0) {
            return Optional.empty();
        }

        int windowSeconds = config.getWindowSeconds() > 0 ? config.getWindowSeconds() : 2_592_000;
        Instant since = context.evaluatedAt().minusSeconds(windowSeconds);

        BigDecimal trailingAvg = ledgerEntryRepository.averageOutgoingDebitSince(context.senderAccountId(), since);
        if (trailingAvg == null || trailingAvg.compareTo(BigDecimal.ZERO) <= 0) {
            return Optional.empty();
        }

        long multiplier = config.getThresholdValue();
        BigDecimal anomalyThreshold = trailingAvg.multiply(BigDecimal.valueOf(multiplier));

        if (BigDecimal.valueOf(context.amountMinor()).compareTo(anomalyThreshold) > 0) {
            long thresholdRounded = anomalyThreshold.setScale(0, RoundingMode.HALF_UP).longValue();
            String detail = String.format(
                    "Transfer amount %d paisa exceeds %dx trailing 30d average (%s paisa; threshold=%d)",
                    context.amountMinor(),
                    multiplier,
                    trailingAvg.setScale(0, RoundingMode.HALF_UP),
                    thresholdRounded
            );
            return Optional.of(new TriggeredRuleResult(
                    RULE_CODE,
                    config.getActionOnHit(),
                    config.getRiskWeight(),
                    context.amountMinor(),
                    thresholdRounded,
                    detail
            ));
        }
        return Optional.empty();
    }
}
