package com.mfs.wallet.fraud;

import com.mfs.wallet.domain.enums.FraudDecision;
import com.mfs.wallet.domain.enums.SanctionTier;
import org.springframework.stereotype.Component;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Duration;
import java.time.Instant;

/**
 * Computes Subjective Logic reputation opinions {@code (b, d, u)} satisfying
 * {@code b + d + u = 1.0000} and DLTF-inspired cost-coupled sanction escalations
 * ({@code NONE -> LIMIT_REDUCED -> COOLDOWN -> FROZEN}) with deterministic decay windows.
 */
@Component
public class SubjectiveLogicTrustCalculator {

    private static final int SCALE = 4;
    private static final BigDecimal ZERO = new BigDecimal("0.0000");
    private static final BigDecimal ONE = new BigDecimal("1.0000");
    private static final BigDecimal MAX_BELIEF = new BigDecimal("0.9500");

    // Evidence accumulation step sizes
    private static final BigDecimal CLEAN_UNCERTAINTY_DECAY = new BigDecimal("0.0500");
    private static final BigDecimal CLEAN_DISBELIEF_FORGIVE = new BigDecimal("0.0100");
    private static final BigDecimal RISK_TO_DISBELIEF_FACTOR = new BigDecimal("0.0025");
    private static final BigDecimal MIN_VIOLATION_DISBELIEF = new BigDecimal("0.0200");
    private static final BigDecimal MAX_VIOLATION_DISBELIEF = new BigDecimal("0.3500");

    // Cost-coupled sanction escalation thresholds on disbelief
    public static final BigDecimal LIMIT_REDUCED_THRESHOLD = new BigDecimal("0.2000");
    public static final BigDecimal COOLDOWN_THRESHOLD = new BigDecimal("0.4000");
    public static final BigDecimal FROZEN_THRESHOLD = new BigDecimal("0.6500");

    // Deterministic sanction decay windows
    public static final Duration LIMIT_REDUCED_DURATION = Duration.ofHours(24);
    public static final Duration COOLDOWN_DURATION = Duration.ofMinutes(15);
    public static final Duration FROZEN_DURATION = Duration.ofHours(72);

    /**
     * Resolves expired sanctions so decay windows automatically lift once {@code sanction_until <= now}.
     */
    public TrustSnapshot resolveEffectiveState(TrustSnapshot current, Instant now) {
        if (current.sanctionTier() != SanctionTier.NONE
                && current.sanctionUntil() != null
                && !current.sanctionUntil().isAfter(now)) {
            return new TrustSnapshot(
                    current.belief(),
                    current.disbelief(),
                    current.uncertainty(),
                    SanctionTier.NONE,
                    null
            );
        }
        return current;
    }

    /**
     * Computes the next Subjective Logic opinion and sanction state after evaluating a transfer.
     */
    public TrustSnapshot updateAfterDecision(
            TrustSnapshot effectiveCurrent,
            FraudDecision decision,
            int totalRiskScore,
            Instant now
    ) {
        if (decision == FraudDecision.ALLOW && totalRiskScore == 0) {
            return applyCleanTransfer(effectiveCurrent);
        }
        return applyRiskViolation(effectiveCurrent, totalRiskScore, now);
    }

    private TrustSnapshot applyCleanTransfer(TrustSnapshot current) {
        BigDecimal b = scale(current.belief());
        BigDecimal d = scale(current.disbelief());
        BigDecimal u = scale(current.uncertainty());

        // Clean behavior shifts uncertainty -> belief and gradually forgives residual disbelief.
        BigDecimal deltaU = u.min(CLEAN_UNCERTAINTY_DECAY);
        BigDecimal deltaD = d.min(CLEAN_DISBELIEF_FORGIVE);

        BigDecimal newD = scale(d.subtract(deltaD));
        BigDecimal candidateB = scale(b.add(deltaU).add(deltaD));
        BigDecimal maxAllowedB = MAX_BELIEF.min(ONE.subtract(newD));
        BigDecimal newB = scale(candidateB.min(maxAllowedB));
        BigDecimal newU = scale(ONE.subtract(newB).subtract(newD));

        if (newU.compareTo(ZERO) < 0) {
            newU = ZERO;
            newB = scale(ONE.subtract(newD));
        }

        return new TrustSnapshot(newB, newD, newU, current.sanctionTier(), current.sanctionUntil());
    }

    private TrustSnapshot applyRiskViolation(TrustSnapshot current, int totalRiskScore, Instant now) {
        BigDecimal b = scale(current.belief());
        BigDecimal d = scale(current.disbelief());
        BigDecimal u = scale(current.uncertainty());

        BigDecimal rawDeltaD = BigDecimal.valueOf(Math.max(1, totalRiskScore))
                .multiply(RISK_TO_DISBELIEF_FACTOR)
                .setScale(SCALE, RoundingMode.HALF_UP);
        BigDecimal deltaD = clamp(rawDeltaD, MIN_VIOLATION_DISBELIEF, MAX_VIOLATION_DISBELIEF);

        BigDecimal newD = scale(d.add(deltaD).min(ONE));
        BigDecimal appliedD = scale(newD.subtract(d));

        // Absorb disbelief growth from uncertainty first, then erode belief if uncertainty hits 0.
        BigDecimal fromU = u.min(appliedD);
        BigDecimal remaining = scale(appliedD.subtract(fromU));
        BigDecimal newB = scale(b.subtract(remaining).max(ZERO));
        BigDecimal newU = scale(ONE.subtract(newB).subtract(newD));
        if (newU.compareTo(ZERO) < 0) {
            newU = ZERO;
            newB = scale(ONE.subtract(newD).max(ZERO));
        }

        // Escalate sanction tier monotonically when disbelief crosses cost-coupled thresholds.
        SanctionTier targetTier = tierForDisbelief(newD);
        SanctionTier finalTier = current.sanctionTier();
        Instant finalUntil = current.sanctionUntil();

        if (targetTier.isMoreSevereThan(current.sanctionTier())) {
            finalTier = targetTier;
            finalUntil = now.plus(durationForTier(targetTier));
        } else if (targetTier != SanctionTier.NONE && targetTier == current.sanctionTier()) {
            // Refresh decay window on repeated violations at the same severity
            Instant refreshed = now.plus(durationForTier(targetTier));
            finalUntil = (finalUntil == null || refreshed.isAfter(finalUntil)) ? refreshed : finalUntil;
        }

        return new TrustSnapshot(newB, newD, newU, finalTier, finalUntil);
    }

    private SanctionTier tierForDisbelief(BigDecimal disbelief) {
        if (disbelief.compareTo(FROZEN_THRESHOLD) >= 0) {
            return SanctionTier.FROZEN;
        }
        if (disbelief.compareTo(COOLDOWN_THRESHOLD) >= 0) {
            return SanctionTier.COOLDOWN;
        }
        if (disbelief.compareTo(LIMIT_REDUCED_THRESHOLD) >= 0) {
            return SanctionTier.LIMIT_REDUCED;
        }
        return SanctionTier.NONE;
    }

    private Duration durationForTier(SanctionTier tier) {
        return switch (tier) {
            case LIMIT_REDUCED -> LIMIT_REDUCED_DURATION;
            case COOLDOWN -> COOLDOWN_DURATION;
            case FROZEN -> FROZEN_DURATION;
            case NONE -> Duration.ZERO;
        };
    }

    private BigDecimal clamp(BigDecimal value, BigDecimal min, BigDecimal max) {
        if (value.compareTo(min) < 0) {
            return min;
        }
        if (value.compareTo(max) > 0) {
            return max;
        }
        return value;
    }

    private BigDecimal scale(BigDecimal value) {
        return value.setScale(SCALE, RoundingMode.HALF_UP);
    }
}
