package com.mfs.wallet.fraud;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.domain.entity.AccountRiskProfile;
import com.mfs.wallet.domain.entity.FraudAuditEvent;
import com.mfs.wallet.domain.enums.FraudDecision;
import com.mfs.wallet.repository.AccountRepository;
import com.mfs.wallet.repository.AccountRiskProfileRepository;
import com.mfs.wallet.repository.FraudAuditEventRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Isolated {@code REQUIRES_NEW} persistence service for immutable {@code fraud_audit_events}
 * and persistent {@code account_risk_profiles} updates.
 *
 * <p>Guarantees that when a transfer is {@code BLOCKED} and throws {@code FraudBlockedException}
 * (rolling back the outer ledger transaction), both the {@code BLOCKED} audit record and the
 * Subjective Logic disbelief/sanction escalation commit durably to MySQL.
 */
@Service
public class FraudAuditService {

    private final AccountRepository accountRepository;
    private final AccountRiskProfileRepository riskProfileRepository;
    private final FraudAuditEventRepository auditEventRepository;
    private final SubjectiveLogicTrustCalculator trustCalculator;
    private final ObjectMapper objectMapper;

    public FraudAuditService(
            AccountRepository accountRepository,
            AccountRiskProfileRepository riskProfileRepository,
            FraudAuditEventRepository auditEventRepository,
            SubjectiveLogicTrustCalculator trustCalculator,
            ObjectMapper objectMapper
    ) {
        this.accountRepository = accountRepository;
        this.riskProfileRepository = riskProfileRepository;
        this.auditEventRepository = auditEventRepository;
        this.trustCalculator = trustCalculator;
        this.objectMapper = objectMapper;
    }

    /**
     * Ensures an {@code account_risk_profiles} row exists in its own committed transaction
     * BEFORE the outer ledger transaction locks {@code accounts} with {@code FOR UPDATE}.
     * This prevents MySQL InnoDB FK parent shared-lock self-deadlocks during {@code REQUIRES_NEW}.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public void ensureRiskProfileExists(Long accountId) {
        if (accountId != null && accountRepository.existsById(accountId)) {
            riskProfileRepository.insertDefaultProfileIfAbsent(accountId);
        }
    }

    @Transactional(readOnly = true)
    public TrustSnapshot loadCurrentTrustSnapshot(Long accountId, Instant now) {
        AccountRiskProfile profile = riskProfileRepository.findById(accountId)
                .orElseGet(() -> new AccountRiskProfile(accountId));
        return trustCalculator.resolveEffectiveState(TrustSnapshot.from(profile), now);
    }

    /**
     * Durably persists the immutable fraud audit event AND updates the account's Subjective Logic
     * trust/sanction profile in a dedicated {@code REQUIRES_NEW} transaction.
     */
    @Transactional(propagation = Propagation.REQUIRES_NEW, isolation = Isolation.READ_COMMITTED)
    public TrustSnapshot recordDecisionAndUpdateProfile(
            String transactionRefId,
            Long accountId,
            Long counterpartyId,
            long amountMinor,
            FraudDecision decision,
            int totalRiskScore,
            List<TriggeredRuleResult> triggeredRules,
            Instant evaluatedAt
    ) {
        AccountRiskProfile profile = riskProfileRepository.findByAccountIdForUpdate(accountId)
                .orElseThrow(() -> new IllegalStateException(
                        "Missing account_risk_profiles row for accountId=" + accountId
                                + "; ensureRiskProfileExists must be invoked before locking accounts"
                ));

        TrustSnapshot effectiveBefore = trustCalculator.resolveEffectiveState(
                TrustSnapshot.from(profile), evaluatedAt
        );
        TrustSnapshot updated = trustCalculator.updateAfterDecision(
                effectiveBefore, decision, totalRiskScore, evaluatedAt
        );

        // Updates only non-FK columns -> InnoDB never acquires a shared lock on parent accounts row.
        profile.applyState(
                updated.belief(),
                updated.disbelief(),
                updated.uncertainty(),
                updated.sanctionTier(),
                updated.sanctionUntil()
        );
        riskProfileRepository.saveAndFlush(profile);

        String triggeredRulesJson = serializeJson(triggeredRules);
        String trustSnapshotJson = serializeTrustSnapshot(effectiveBefore);

        FraudAuditEvent auditEvent = new FraudAuditEvent(
                transactionRefId,
                accountId,
                counterpartyId,
                amountMinor,
                decision,
                totalRiskScore,
                triggeredRulesJson,
                trustSnapshotJson
        );
        auditEventRepository.save(auditEvent);

        return updated;
    }

    private String serializeTrustSnapshot(TrustSnapshot snapshot) {
        Map<String, Object> payload = new LinkedHashMap<>();
        payload.put("belief", snapshot.belief());
        payload.put("disbelief", snapshot.disbelief());
        payload.put("uncertainty", snapshot.uncertainty());
        payload.put("sanctionTier", snapshot.sanctionTier().name());
        return serializeJson(payload);
    }

    private String serializeJson(Object value) {
        try {
            return objectMapper.writeValueAsString(value);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize fraud audit JSON payload", ex);
        }
    }
}
