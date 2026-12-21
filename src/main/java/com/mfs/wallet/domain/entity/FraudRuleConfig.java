package com.mfs.wallet.domain.entity;

import com.mfs.wallet.domain.enums.FraudAction;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "fraud_rules_config")
public class FraudRuleConfig {

    @Id
    @Column(name = "rule_code", nullable = false, length = 64)
    private String ruleCode;

    @Column(name = "enabled", nullable = false, columnDefinition = "BOOLEAN")
    private boolean enabled;

    @Column(name = "threshold_value", nullable = false)
    private long thresholdValue;

    @Column(name = "window_seconds", nullable = false)
    private int windowSeconds;

    @Column(name = "risk_weight", nullable = false)
    private int riskWeight;

    @Enumerated(EnumType.STRING)
    @Column(name = "action_on_hit", nullable = false, length = 16, columnDefinition = "VARCHAR(16)")
    private FraudAction actionOnHit;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "updated_at", nullable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant updatedAt;

    protected FraudRuleConfig() {
        // Required by JPA
    }

    public FraudRuleConfig(
            String ruleCode,
            boolean enabled,
            long thresholdValue,
            int windowSeconds,
            int riskWeight,
            FraudAction actionOnHit,
            String description
    ) {
        this.ruleCode = Objects.requireNonNull(ruleCode, "ruleCode must not be null");
        this.enabled = enabled;
        this.thresholdValue = thresholdValue;
        this.windowSeconds = windowSeconds;
        this.riskWeight = riskWeight;
        this.actionOnHit = Objects.requireNonNull(actionOnHit, "actionOnHit must not be null");
        this.description = description;
    }

    @PrePersist
    @PreUpdate
    void touch() {
        this.updatedAt = Instant.now();
    }

    public String getRuleCode() {
        return ruleCode;
    }

    public boolean isEnabled() {
        return enabled;
    }

    public void setEnabled(boolean enabled) {
        this.enabled = enabled;
    }

    public long getThresholdValue() {
        return thresholdValue;
    }

    public void setThresholdValue(long thresholdValue) {
        this.thresholdValue = thresholdValue;
    }

    public int getWindowSeconds() {
        return windowSeconds;
    }

    public void setWindowSeconds(int windowSeconds) {
        this.windowSeconds = windowSeconds;
    }

    public int getRiskWeight() {
        return riskWeight;
    }

    public void setRiskWeight(int riskWeight) {
        this.riskWeight = riskWeight;
    }

    public FraudAction getActionOnHit() {
        return actionOnHit;
    }

    public void setActionOnHit(FraudAction actionOnHit) {
        this.actionOnHit = Objects.requireNonNull(actionOnHit, "actionOnHit must not be null");
    }

    public String getDescription() {
        return description;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
