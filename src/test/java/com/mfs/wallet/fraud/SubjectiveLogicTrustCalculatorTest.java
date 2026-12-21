package com.mfs.wallet.fraud;

import com.mfs.wallet.domain.entity.AccountRiskProfile;
import com.mfs.wallet.domain.enums.FraudDecision;
import com.mfs.wallet.domain.enums.SanctionTier;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Instant;

import static org.assertj.core.api.Assertions.assertThat;

class SubjectiveLogicTrustCalculatorTest {

    private final SubjectiveLogicTrustCalculator calculator = new SubjectiveLogicTrustCalculator();

    @Test
    void cleanTransfersIncreaseBeliefDecreaseUncertaintyAndPreserveSimplex() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        TrustSnapshot state = new TrustSnapshot(
                AccountRiskProfile.INITIAL_BELIEF,
                AccountRiskProfile.INITIAL_DISBELIEF,
                AccountRiskProfile.INITIAL_UNCERTAINTY,
                SanctionTier.NONE,
                null
        );

        for (int i = 0; i < 10; i++) {
            TrustSnapshot next = calculator.updateAfterDecision(state, FraudDecision.ALLOW, 0, now);
            assertSimplex(next);
            assertThat(next.belief()).isGreaterThan(state.belief());
            assertThat(next.uncertainty()).isLessThan(state.uncertainty());
            assertThat(next.sanctionTier()).isEqualTo(SanctionTier.NONE);
            state = next;
        }

        // After 10 clean transfers, uncertainty drops below 0.5000 (enabling HIGH_AMOUNT_ANOMALY baseline)
        assertThat(state.uncertainty()).isLessThan(new BigDecimal("0.5000"));
    }

    @Test
    void repeatedRiskViolationsEscalateDisbeliefThroughAllSanctionTiers() {
        Instant now = Instant.parse("2026-01-01T00:00:00Z");
        TrustSnapshot state = new TrustSnapshot(
                new BigDecimal("0.1000"),
                new BigDecimal("0.0000"),
                new BigDecimal("0.9000"),
                SanctionTier.NONE,
                null
        );

        // Risk score 45 -> +0.1125 disbelief per event
        state = calculator.updateAfterDecision(state, FraudDecision.BLOCKED, 45, now);
        assertSimplex(state);
        assertThat(state.disbelief()).isEqualByComparingTo("0.1125");
        assertThat(state.sanctionTier()).isEqualTo(SanctionTier.NONE);

        // 2nd hit -> 0.2250 >= 0.2000 -> LIMIT_REDUCED (24h decay)
        state = calculator.updateAfterDecision(state, FraudDecision.BLOCKED, 45, now);
        assertSimplex(state);
        assertThat(state.disbelief()).isEqualByComparingTo("0.2250");
        assertThat(state.sanctionTier()).isEqualTo(SanctionTier.LIMIT_REDUCED);
        assertThat(state.sanctionUntil()).isEqualTo(now.plus(SubjectiveLogicTrustCalculator.LIMIT_REDUCED_DURATION));

        // 3rd & 4th hits -> 0.4500 >= 0.4000 -> COOLDOWN (15m decay)
        state = calculator.updateAfterDecision(state, FraudDecision.BLOCKED, 45, now);
        state = calculator.updateAfterDecision(state, FraudDecision.BLOCKED, 45, now);
        assertSimplex(state);
        assertThat(state.disbelief()).isEqualByComparingTo("0.4500");
        assertThat(state.sanctionTier()).isEqualTo(SanctionTier.COOLDOWN);
        assertThat(state.sanctionUntil()).isEqualTo(now.plus(SubjectiveLogicTrustCalculator.COOLDOWN_DURATION));

        // 5th & 6th hits -> 0.6750 >= 0.6500 -> FROZEN (72h decay)
        state = calculator.updateAfterDecision(state, FraudDecision.BLOCKED, 45, now);
        state = calculator.updateAfterDecision(state, FraudDecision.BLOCKED, 45, now);
        assertSimplex(state);
        assertThat(state.disbelief()).isEqualByComparingTo("0.6750");
        assertThat(state.sanctionTier()).isEqualTo(SanctionTier.FROZEN);
        assertThat(state.sanctionUntil()).isEqualTo(now.plus(SubjectiveLogicTrustCalculator.FROZEN_DURATION));
    }

    @Test
    void expiredSanctionWindowDecaysBackToNone() {
        Instant t0 = Instant.parse("2026-01-01T00:00:00Z");
        TrustSnapshot cooldown = new TrustSnapshot(
                new BigDecimal("0.1000"),
                new BigDecimal("0.4500"),
                new BigDecimal("0.4500"),
                SanctionTier.COOLDOWN,
                t0.plusSeconds(900)
        );

        TrustSnapshot stillActive = calculator.resolveEffectiveState(cooldown, t0.plusSeconds(600));
        assertThat(stillActive.sanctionTier()).isEqualTo(SanctionTier.COOLDOWN);

        TrustSnapshot decayed = calculator.resolveEffectiveState(cooldown, t0.plusSeconds(901));
        assertThat(decayed.sanctionTier()).isEqualTo(SanctionTier.NONE);
        assertThat(decayed.sanctionUntil()).isNull();
        assertSimplex(decayed);
    }

    private void assertSimplex(TrustSnapshot s) {
        BigDecimal sum = s.belief().add(s.disbelief()).add(s.uncertainty());
        assertThat(sum).isEqualByComparingTo(BigDecimal.ONE);
        assertThat(s.belief()).isBetween(BigDecimal.ZERO, BigDecimal.ONE);
        assertThat(s.disbelief()).isBetween(BigDecimal.ZERO, BigDecimal.ONE);
        assertThat(s.uncertainty()).isBetween(BigDecimal.ZERO, BigDecimal.ONE);
    }
}
