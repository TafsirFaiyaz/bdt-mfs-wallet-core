package com.mfs.wallet.domain.entity;

import com.mfs.wallet.domain.enums.FraudDecision;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.Objects;

/**
 * Append-only audit record for every fraud &amp; velocity evaluation.
 * Committed inside {@code REQUIRES_NEW} so BLOCKED transfer attempts remain
 * durably logged even when the outer ledger transaction rolls back.
 */
@Entity
@Immutable
@Table(name = "fraud_audit_events")
public class FraudAuditEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_ref_id", updatable = false, length = 36, columnDefinition = "CHAR(36)")
    private String transactionRefId;

    @Column(name = "account_id", nullable = false, updatable = false)
    private Long accountId;

    @Column(name = "counterparty_id", nullable = false, updatable = false)
    private Long counterpartyId;

    @Column(name = "amount_minor", nullable = false, updatable = false)
    private long amountMinor;

    @Enumerated(EnumType.STRING)
    @Column(name = "decision", nullable = false, updatable = false, length = 16, columnDefinition = "VARCHAR(16)")
    private FraudDecision decision;

    @Column(name = "total_risk_score", nullable = false, updatable = false)
    private int totalRiskScore;

    @Column(name = "triggered_rules", nullable = false, updatable = false, columnDefinition = "JSON")
    private String triggeredRules;

    @Column(name = "account_trust_snapshot", nullable = false, updatable = false, columnDefinition = "JSON")
    private String accountTrustSnapshot;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant createdAt;

    protected FraudAuditEvent() {
        // Required by JPA
    }

    public FraudAuditEvent(
            String transactionRefId,
            Long accountId,
            Long counterpartyId,
            long amountMinor,
            FraudDecision decision,
            int totalRiskScore,
            String triggeredRules,
            String accountTrustSnapshot
    ) {
        this.transactionRefId = transactionRefId;
        this.accountId = Objects.requireNonNull(accountId, "accountId must not be null");
        this.counterpartyId = Objects.requireNonNull(counterpartyId, "counterpartyId must not be null");
        this.amountMinor = amountMinor;
        this.decision = Objects.requireNonNull(decision, "decision must not be null");
        this.totalRiskScore = totalRiskScore;
        this.triggeredRules = Objects.requireNonNull(triggeredRules, "triggeredRules must not be null");
        this.accountTrustSnapshot = Objects.requireNonNull(accountTrustSnapshot, "accountTrustSnapshot must not be null");
    }

    @PrePersist
    void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public Long getId() {
        return id;
    }

    public String getTransactionRefId() {
        return transactionRefId;
    }

    public Long getAccountId() {
        return accountId;
    }

    public Long getCounterpartyId() {
        return counterpartyId;
    }

    public long getAmountMinor() {
        return amountMinor;
    }

    public FraudDecision getDecision() {
        return decision;
    }

    public int getTotalRiskScore() {
        return totalRiskScore;
    }

    public String getTriggeredRules() {
        return triggeredRules;
    }

    public String getAccountTrustSnapshot() {
        return accountTrustSnapshot;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
