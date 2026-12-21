package com.mfs.wallet.fraud;

import com.mfs.wallet.domain.entity.FraudRuleConfig;
import com.mfs.wallet.domain.enums.FraudAction;
import com.mfs.wallet.domain.enums.FraudDecision;
import com.mfs.wallet.domain.enums.SanctionTier;
import com.mfs.wallet.domain.enums.TransactionType;
import com.mfs.wallet.exception.FraudBlockedException;
import com.mfs.wallet.fraud.rules.DailyOutflowLimitRule;
import com.mfs.wallet.fraud.rules.HighAmountAnomalyRule;
import com.mfs.wallet.fraud.rules.NewRecipientSpikeRule;
import com.mfs.wallet.fraud.rules.RapidBurstVelocityRule;
import com.mfs.wallet.fraud.rules.StructuringSmurfingRule;
import com.mfs.wallet.repository.FraudRuleConfigRepository;
import com.mfs.wallet.repository.LedgerEntryRepository;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Optional;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyInt;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FraudRulesUnitTest {

    @Mock
    private LedgerEntryRepository ledgerEntryRepository;
    @Mock
    private FraudRuleConfigRepository ruleConfigRepository;
    @Mock
    private FraudAuditService fraudAuditService;

    private final Instant now = Instant.parse("2026-01-01T12:00:00Z");

    @Test
    void dailyOutflowLimitRuleHalvesThresholdUnderLimitReducedSanction() {
        DailyOutflowLimitRule rule = new DailyOutflowLimitRule(ledgerEntryRepository);
        FraudRuleConfig config = new FraudRuleConfig(
                DailyOutflowLimitRule.RULE_CODE, true, 5_000_000L, 86_400, 60, FraudAction.BLOCK, ""
        );
        when(ledgerEntryRepository.sumOutgoingDebitsSince(eq(1L), any())).thenReturn(2_000_000L);

        // Standard account: 2,000,000 + 600,000 = 2,600,000 <= 5,000,000 -> ALLOW
        FraudEvaluationContext normalCtx = ctx(1L, 2L, 600_000L, trust("0.5000", "0.0000", "0.5000", SanctionTier.NONE));
        assertThat(rule.evaluate(normalCtx, config)).isEmpty();

        // LIMIT_REDUCED account: effective limit halved to 2,500,000 -> 2,600,000 > 2,500,000 -> BLOCK
        FraudEvaluationContext reducedCtx = ctx(1L, 2L, 600_000L, trust("0.4000", "0.2500", "0.3500", SanctionTier.LIMIT_REDUCED));
        Optional<TriggeredRuleResult> hit = rule.evaluate(reducedCtx, config);
        assertThat(hit).isPresent();
        assertThat(hit.get().thresholdValue()).isEqualTo(2_500_000L);
        assertThat(hit.get().action()).isEqualTo(FraudAction.BLOCK);
    }

    @Test
    void rapidBurstVelocityRuleTriggersAtConfiguredThreshold() {
        RapidBurstVelocityRule rule = new RapidBurstVelocityRule(ledgerEntryRepository);
        FraudRuleConfig config = new FraudRuleConfig(
                RapidBurstVelocityRule.RULE_CODE, true, 5L, 60, 45, FraudAction.BLOCK, ""
        );
        FraudEvaluationContext context = ctx(1L, 2L, 10_000L, trust("0.1000", "0.0000", "0.9000", SanctionTier.NONE));

        when(ledgerEntryRepository.countOutgoingDebitsSince(eq(1L), any())).thenReturn(3L);
        assertThat(rule.evaluate(context, config)).isEmpty();

        when(ledgerEntryRepository.countOutgoingDebitsSince(eq(1L), any())).thenReturn(4L);
        Optional<TriggeredRuleResult> hit = rule.evaluate(context, config);
        assertThat(hit).isPresent();
        assertThat(hit.get().observedValue()).isEqualTo(5L);
    }

    @Test
    void structuringSmurfingRuleFlagsThreeTransfersIn80To99PercentBand() {
        StructuringSmurfingRule rule = new StructuringSmurfingRule(ledgerEntryRepository);
        FraudRuleConfig config = new FraudRuleConfig(
                StructuringSmurfingRule.RULE_CODE, true, 1_000_000L, 600, 40, FraudAction.FLAG, ""
        );

        // Outside 80%-99% band (500,000 paisa) -> ignored
        assertThat(rule.evaluate(ctx(1L, 2L, 500_000L, trust("0.5000", "0.0000", "0.5000", SanctionTier.NONE)), config))
                .isEmpty();

        // Inside 80%-99% band (950,000 paisa) with 2 prior hits -> total 3 -> FLAGGED
        when(ledgerEntryRepository.countOutgoingDebitsInBandSince(eq(1L), any(), eq(800_000L), eq(990_000L)))
                .thenReturn(2L);
        Optional<TriggeredRuleResult> hit = rule.evaluate(
                ctx(1L, 2L, 950_000L, trust("0.5000", "0.0000", "0.5000", SanctionTier.NONE)),
                config
        );
        assertThat(hit).isPresent();
        assertThat(hit.get().action()).isEqualTo(FraudAction.FLAG);
    }

    @Test
    void highAmountAnomalyRuleOnlyEvaluatesWhenUncertaintyBelowHalf() {
        HighAmountAnomalyRule rule = new HighAmountAnomalyRule(ledgerEntryRepository);
        FraudRuleConfig config = new FraudRuleConfig(
                HighAmountAnomalyRule.RULE_CODE, true, 5L, 2_592_000, 35, FraudAction.FLAG, ""
        );

        // New account with uncertainty = 0.8000 -> suppressed
        FraudEvaluationContext newAccountCtx = ctx(1L, 2L, 500_000L, trust("0.2000", "0.0000", "0.8000", SanctionTier.NONE));
        assertThat(rule.evaluate(newAccountCtx, config)).isEmpty();

        // Established account with uncertainty = 0.3000 and trailing avg 10,000 -> 60,000 > 5 * 10,000 -> FLAGGED
        when(ledgerEntryRepository.averageOutgoingDebitSince(eq(1L), any())).thenReturn(new BigDecimal("10000.00"));
        FraudEvaluationContext matureCtx = ctx(1L, 2L, 60_000L, trust("0.7000", "0.0000", "0.3000", SanctionTier.NONE));
        Optional<TriggeredRuleResult> hit = rule.evaluate(matureCtx, config);
        assertThat(hit).isPresent();
        assertThat(hit.get().thresholdValue()).isEqualTo(50_000L);
    }

    @Test
    void newRecipientSpikeRuleCountsDistinctNewRecipientsIncludingCurrent() {
        NewRecipientSpikeRule rule = new NewRecipientSpikeRule(ledgerEntryRepository);
        FraudRuleConfig config = new FraudRuleConfig(
                NewRecipientSpikeRule.RULE_CODE, true, 4L, 900, 30, FraudAction.FLAG, ""
        );

        when(ledgerEntryRepository.findDistinctNewRecipientIdsSince(eq(1L), any())).thenReturn(List.of(10L, 11L, 12L));
        when(ledgerEntryRepository.hasPriorTransferToCounterpartyBefore(eq(1L), eq(13L), any())).thenReturn(0);

        Optional<TriggeredRuleResult> hit = rule.evaluate(
                ctx(1L, 13L, 5_000L, trust("0.5000", "0.0000", "0.5000", SanctionTier.NONE)),
                config
        );
        assertThat(hit).isPresent();
        assertThat(hit.get().observedValue()).isEqualTo(4L);
    }

    @Test
    void fraudEvaluationServiceRecordsAuditInRequiresNewBeforeThrowingFraudBlocked() {
        RapidBurstVelocityRule burstRule = new RapidBurstVelocityRule(ledgerEntryRepository);
        FraudRuleConfig burstCfg = new FraudRuleConfig(
                RapidBurstVelocityRule.RULE_CODE, true, 5L, 60, 45, FraudAction.BLOCK, ""
        );
        TrustSnapshot before = trust("0.1000", "0.0000", "0.9000", SanctionTier.NONE);
        TrustSnapshot after = trust("0.1000", "0.1125", "0.7875", SanctionTier.NONE);

        when(fraudAuditService.loadCurrentTrustSnapshot(eq(1L), any())).thenReturn(before);
        when(ruleConfigRepository.findAllByEnabledTrue()).thenReturn(List.of(burstCfg));
        when(ledgerEntryRepository.countOutgoingDebitsSince(eq(1L), any())).thenReturn(4L);
        when(fraudAuditService.recordDecisionAndUpdateProfile(
                eq("ref-1"), eq(1L), eq(2L), eq(10_000L), eq(FraudDecision.BLOCKED), eq(45), anyList(), any()
        )).thenReturn(after);

        FraudEvaluationService service = new FraudEvaluationService(
                List.of(burstRule), ruleConfigRepository, fraudAuditService
        );

        assertThatThrownBy(() -> service.evaluateOutgoingTransfer(
                1L, 2L, 10_000L, TransactionType.P2P_TRANSFER, "ref-1"
        ))
                .isInstanceOf(FraudBlockedException.class)
                .hasMessageContaining("RAPID_BURST_VELOCITY");

        verify(fraudAuditService).recordDecisionAndUpdateProfile(
                eq("ref-1"), eq(1L), eq(2L), eq(10_000L), eq(FraudDecision.BLOCKED), eq(45), anyList(), any()
        );
    }

    private FraudEvaluationContext ctx(Long sender, Long receiver, long amountMinor, TrustSnapshot trust) {
        return new FraudEvaluationContext(sender, receiver, amountMinor, TransactionType.P2P_TRANSFER, "ref", trust, now);
    }

    private TrustSnapshot trust(String b, String d, String u, SanctionTier tier) {
        return new TrustSnapshot(new BigDecimal(b), new BigDecimal(d), new BigDecimal(u), tier, null);
    }
}
