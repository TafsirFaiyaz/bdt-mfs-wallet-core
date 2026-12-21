package com.mfs.wallet.fraud.rules;

import com.mfs.wallet.domain.entity.FraudRuleConfig;
import com.mfs.wallet.fraud.FraudEvaluationContext;
import com.mfs.wallet.fraud.FraudRule;
import com.mfs.wallet.fraud.TriggeredRuleResult;
import com.mfs.wallet.repository.LedgerEntryRepository;
import org.springframework.stereotype.Component;

import java.time.Instant;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;

/**
 * Flags outgoing fan-out spikes when an account sends funds to >= N (default 4)
 * distinct brand-new recipients within the rolling window (default 15 minutes).
 */
@Component
public class NewRecipientSpikeRule implements FraudRule {

    public static final String RULE_CODE = "NEW_RECIPIENT_SPIKE";

    private final LedgerEntryRepository ledgerEntryRepository;

    public NewRecipientSpikeRule(LedgerEntryRepository ledgerEntryRepository) {
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    @Override
    public String ruleCode() {
        return RULE_CODE;
    }

    @Override
    public Optional<TriggeredRuleResult> evaluate(FraudEvaluationContext context, FraudRuleConfig config) {
        int windowSeconds = config.getWindowSeconds() > 0 ? config.getWindowSeconds() : 900;
        Instant since = context.evaluatedAt().minusSeconds(windowSeconds);

        List<Long> recentNewRecipients = ledgerEntryRepository.findDistinctNewRecipientIdsSince(
                context.senderAccountId(), since
        );
        Set<Long> newRecipients = new HashSet<>(recentNewRecipients);

        boolean currentIsNew = ledgerEntryRepository.hasPriorTransferToCounterpartyBefore(
                context.senderAccountId(), context.counterpartyAccountId(), since
        ) == 0;
        if (currentIsNew) {
            newRecipients.add(context.counterpartyAccountId());
        }

        long observedDistinctNew = newRecipients.size();
        long threshold = config.getThresholdValue();

        if (observedDistinctNew >= threshold) {
            String detail = String.format(
                    "Sent to %d distinct new recipients in %ds (threshold=%d)",
                    observedDistinctNew, windowSeconds, threshold
            );
            return Optional.of(new TriggeredRuleResult(
                    RULE_CODE,
                    config.getActionOnHit(),
                    config.getRiskWeight(),
                    observedDistinctNew,
                    threshold,
                    detail
            ));
        }
        return Optional.empty();
    }
}
