package com.mfs.wallet.domain.entity;

import com.mfs.wallet.domain.enums.SanctionTier;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Objects;

/**
 * Per-account Subjective Logic trust profile {@code (belief, disbelief, uncertainty)}
 * with cost-coupled sanction tiers ({@code NONE -> LIMIT_REDUCED -> COOLDOWN -> FROZEN}).
 *
 * <p>Always maintains the exact simplex invariant: {@code belief + disbelief + uncertainty = 1.0000}.
 */
@Entity
@Table(name = "account_risk_profiles")
public class AccountRiskProfile {

    public static final BigDecimal INITIAL_BELIEF = new BigDecimal("0.1000");
    public static final BigDecimal INITIAL_DISBELIEF = new BigDecimal("0.0000");
    public static final BigDecimal INITIAL_UNCERTAINTY = new BigDecimal("0.9000");

    @Id
    @Column(name = "account_id", nullable = false, updatable = false)
    private Long accountId;

    @Column(name = "belief", nullable = false, precision = 5, scale = 4)
    private BigDecimal belief = INITIAL_BELIEF;

    @Column(name = "disbelief", nullable = false, precision = 5, scale = 4)
    private BigDecimal disbelief = INITIAL_DISBELIEF;

    @Column(name = "uncertainty", nullable = false, precision = 5, scale = 4)
    private BigDecimal uncertainty = INITIAL_UNCERTAINTY;

    @Enumerated(EnumType.STRING)
    @Column(name = "sanction_tier", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private SanctionTier sanctionTier = SanctionTier.NONE;

    @Column(name = "sanction_until", columnDefinition = "TIMESTAMP(6)")
    private Instant sanctionUntil;

    @Column(name = "updated_at", nullable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant updatedAt;

    protected AccountRiskProfile() {
        // Required by JPA
    }

    public AccountRiskProfile(Long accountId) {
        this.accountId = Objects.requireNonNull(accountId, "accountId must not be null");
        this.belief = INITIAL_BELIEF;
        this.disbelief = INITIAL_DISBELIEF;
        this.uncertainty = INITIAL_UNCERTAINTY;
        this.sanctionTier = SanctionTier.NONE;
        this.sanctionUntil = null;
    }

    public AccountRiskProfile(
            Long accountId,
            BigDecimal belief,
            BigDecimal disbelief,
            BigDecimal uncertainty,
            SanctionTier sanctionTier,
            Instant sanctionUntil
    ) {
        this.accountId = Objects.requireNonNull(accountId, "accountId must not be null");
        applyState(belief, disbelief, uncertainty, sanctionTier, sanctionUntil);
    }

    @PrePersist
    @PreUpdate
    void touch() {
        this.updatedAt = Instant.now();
    }

    public void applyState(
            BigDecimal belief,
            BigDecimal disbelief,
            BigDecimal uncertainty,
            SanctionTier sanctionTier,
            Instant sanctionUntil
    ) {
        BigDecimal sum = belief.add(disbelief).add(uncertainty);
        if (sum.compareTo(BigDecimal.ONE) != 0) {
            throw new IllegalArgumentException(
                    "Subjective Logic simplex violated: belief + disbelief + uncertainty must equal 1.0000 (got " + sum + ")"
            );
        }
        this.belief = belief;
        this.disbelief = disbelief;
        this.uncertainty = uncertainty;
        this.sanctionTier = Objects.requireNonNull(sanctionTier, "sanctionTier must not be null");
        this.sanctionUntil = sanctionUntil;
        this.updatedAt = Instant.now();
    }

    public Long getAccountId() {
        return accountId;
    }

    public BigDecimal getBelief() {
        return belief;
    }

    public BigDecimal getDisbelief() {
        return disbelief;
    }

    public BigDecimal getUncertainty() {
        return uncertainty;
    }

    public SanctionTier getSanctionTier() {
        return sanctionTier;
    }

    public Instant getSanctionUntil() {
        return sanctionUntil;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
