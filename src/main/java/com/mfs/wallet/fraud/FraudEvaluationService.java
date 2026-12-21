package com.mfs.wallet.fraud;

import com.mfs.wallet.domain.entity.FraudRuleConfig;
import com.mfs.wallet.domain.enums.FraudAction;
import com.mfs.wallet.domain.enums.FraudDecision;
import com.mfs.wallet.domain.enums.SanctionTier;
import com.mfs.wallet.domain.enums.TransactionType;
import com.mfs.wallet.exception.FraudBlockedException;
import com.mfs.wallet.repository.FraudRuleConfigRepository;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * Orchestrates live-configured {@link FraudRule} evaluation, Subjective Logic
 * sanction checks, and rollback-safe {@code REQUIRES_NEW} audit persistence.
 */
@Service
public class FraudEvaluationService {

    private static final Logger log = LoggerFactory.getLogger(FraudEvaluationService.class);

    public static final String RULE_SANCTION_FROZEN = "SANCTION_ACCOUNT_FROZEN";
    public static final String RULE_SANCTION_COOLDOWN = "SANCTION_COOLDOWN_ACTIVE";

    private final List<FraudRule> fraudRules;
    private final FraudRuleConfigRepository ruleConfigRepository;
    private final FraudAuditService fraudAuditService;

    public FraudEvaluationService(
            List<FraudRule> fraudRules,
            FraudRuleConfigRepository ruleConfigRepository,
            FraudAuditService fraudAuditService
    ) {
        this.fraudRules = List.copyOf(fraudRules);
        this.ruleConfigRepository = ruleConfigRepository;
        this.fraudAuditService = fraudAuditService;
    }

    public void ensureProfileInitialized(Long accountId) {
        fraudAuditService.ensureRiskProfileExists(accountId);
    }

    /**
     * Evaluates an outgoing transfer against active sanctions and all enabled DB-configured
     * fraud rules, commits the immutable audit event + reputation update in {@code REQUIRES_NEW},
     * and throws {@link FraudBlockedException} if the decision is {@code BLOCKED}.
     */
    public FraudEvaluationResult evaluateOutgoingTransfer(
            Long senderAccountId,
            Long counterpartyAccountId,
            long amountMinor,
            TransactionType transactionType,
            String transactionRefId
    ) {
        Instant now = Instant.now();
        TrustSnapshot currentTrust = fraudAuditService.loadCurrentTrustSnapshot(senderAccountId, now);

        List<TriggeredRuleResult> triggered = new ArrayList<>();
        boolean blocked = false;

        // 1. Enforce active cost-coupled sanctions before running velocity rules.
        if (currentTrust.sanctionTier() == SanctionTier.FROZEN) {
            triggered.add(new TriggeredRuleResult(
                    RULE_SANCTION_FROZEN,
                    FraudAction.BLOCK,
                    100,
                    1L,
                    1L,
                    "Account is under FROZEN risk sanction until " + currentTrust.sanctionUntil()
            ));
            blocked = true;
        } else if (currentTrust.sanctionTier() == SanctionTier.COOLDOWN
                && currentTrust.sanctionUntil() != null
                && currentTrust.sanctionUntil().isAfter(now)) {
            triggered.add(new TriggeredRuleResult(
                    RULE_SANCTION_COOLDOWN,
                    FraudAction.BLOCK,
                    50,
                    1L,
                    1L,
                    "Account is under COOLDOWN risk sanction until " + currentTrust.sanctionUntil()
            ));
            blocked = true;
        }

        // 2. Evaluate all dynamically configured enabled rules from MySQL.
        Map<String, FraudRuleConfig> enabledConfigs = ruleConfigRepository.findAllByEnabledTrue().stream()
                .collect(Collectors.toMap(FraudRuleConfig::getRuleCode, Function.identity()));

        FraudEvaluationContext context = new FraudEvaluationContext(
                senderAccountId,
                counterpartyAccountId,
                amountMinor,
                transactionType,
                transactionRefId,
                currentTrust,
                now
        );

        for (FraudRule rule : fraudRules) {
            FraudRuleConfig config = enabledConfigs.get(rule.ruleCode());
            if (config == null || !config.isEnabled()) {
                continue;
            }
            rule.evaluate(context, config).ifPresent(triggered::add);
        }

        int totalRiskScore = 0;
        for (TriggeredRuleResult hit : triggered) {
            totalRiskScore += hit.riskWeight();
            if (hit.action() == FraudAction.BLOCK) {
                blocked = true;
            }
        }

        FraudDecision decision;
        if (blocked) {
            decision = FraudDecision.BLOCKED;
        } else if (!triggered.isEmpty()) {
            decision = FraudDecision.FLAGGED;
        } else {
            decision = FraudDecision.ALLOW;
        }

        // 3. Commit immutable audit record & Subjective Logic profile update in REQUIRES_NEW.
        TrustSnapshot updatedTrust = fraudAuditService.recordDecisionAndUpdateProfile(
                transactionRefId,
                senderAccountId,
                counterpartyAccountId,
                amountMinor,
                decision,
                totalRiskScore,
                triggered,
                now
        );

        if (decision == FraudDecision.BLOCKED) {
            List<String> ruleCodes = triggered.stream().map(TriggeredRuleResult::ruleCode).toList();
            log.warn(
                    "BLOCKED outgoing {} [ref={}, account={}, counterparty={}, amount={} paisa, score={}, rules={}]",
                    transactionType, transactionRefId, senderAccountId, counterpartyAccountId,
                    amountMinor, totalRiskScore, ruleCodes
            );
            throw new FraudBlockedException(senderAccountId, totalRiskScore, ruleCodes);
        }

        if (decision == FraudDecision.FLAGGED) {
            log.info(
                    "FLAGGED outgoing {} [ref={}, account={}, score={}, rules={}]",
                    transactionType, transactionRefId, senderAccountId, totalRiskScore,
                    triggered.stream().map(TriggeredRuleResult::ruleCode).toList()
            );
        }

        return new FraudEvaluationResult(decision, totalRiskScore, triggered, currentTrust, updatedTrust);
    }
}
