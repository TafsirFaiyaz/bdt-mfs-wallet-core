package com.mfs.wallet.fraud;

import com.mfs.wallet.domain.entity.Account;
import com.mfs.wallet.domain.entity.AccountRiskProfile;
import com.mfs.wallet.domain.entity.FraudRuleConfig;
import com.mfs.wallet.domain.enums.AccountType;
import com.mfs.wallet.domain.enums.FraudDecision;
import com.mfs.wallet.domain.enums.SanctionTier;
import com.mfs.wallet.exception.FraudBlockedException;
import com.mfs.wallet.fraud.rules.DailyOutflowLimitRule;
import com.mfs.wallet.fraud.rules.RapidBurstVelocityRule;
import com.mfs.wallet.repository.AccountRepository;
import com.mfs.wallet.repository.AccountRiskProfileRepository;
import com.mfs.wallet.repository.FraudAuditEventRepository;
import com.mfs.wallet.repository.FraudRuleConfigRepository;
import com.mfs.wallet.repository.JournalTransactionRepository;
import com.mfs.wallet.repository.LedgerEntryRepository;
import com.mfs.wallet.service.AccountService;
import com.mfs.wallet.service.LedgerTransferService;
import com.mfs.wallet.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;

import java.math.BigDecimal;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class FraudAndReputationIntegrationTest extends AbstractMySqlIntegrationTest {

    @Autowired
    private AccountService accountService;
    @Autowired
    private LedgerTransferService ledgerTransferService;
    @Autowired
    private AccountRepository accountRepository;
    @Autowired
    private JournalTransactionRepository journalTransactionRepository;
    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;
    @Autowired
    private FraudRuleConfigRepository ruleConfigRepository;
    @Autowired
    private FraudAuditEventRepository auditEventRepository;
    @Autowired
    private AccountRiskProfileRepository riskProfileRepository;
    @Autowired
    private TestRestTemplate restTemplate;

    @Test
    void rapidBurstCommitsBlockedAuditInRequiresNewLeavesZeroLedgerRowsAndEscalatesToLimitReduced() {
        Account sender = seedFundedWallet("FRAUD_BURST_A_" + shortId(), 5_000_000L);
        Account receiver = seedEmptyWallet("FRAUD_BURST_B_" + shortId());

        // Transfers 1..4 succeed (< burst threshold 5)
        for (int i = 0; i < 4; i++) {
            ledgerTransferService.executeTransfer(sender.getId(), receiver.getId(), 10_000L, null, "burst-" + i);
        }

        long balanceAfterFour = accountRepository.findById(sender.getId()).orElseThrow().getBalanceMinor();
        long txnCountAfterFour = journalTransactionRepository.count();
        int ledgerEntriesAfterFour = ledgerEntryRepository.findByAccountIdOrderByIdDesc(sender.getId()).size();
        assertThat(balanceAfterFour).isEqualTo(4_960_000L);

        // Transfers 5 & 6 exceed RAPID_BURST_VELOCITY -> BLOCKED (0 ledger rows, durable BLOCKED audit, LIMIT_REDUCED!)
        for (int i = 4; i < 6; i++) {
            final int idx = i;
            assertThatThrownBy(() -> ledgerTransferService.executeTransfer(
                    sender.getId(), receiver.getId(), 10_000L, null, "burst-" + idx
            )).isInstanceOf(FraudBlockedException.class);
        }

        // Verify outer ledger transaction rolled back cleanly (zero new ledger rows or balance drift)
        assertThat(accountRepository.findById(sender.getId()).orElseThrow().getBalanceMinor()).isEqualTo(balanceAfterFour);
        assertThat(journalTransactionRepository.count()).isEqualTo(txnCountAfterFour);
        assertThat(ledgerEntryRepository.findByAccountIdOrderByIdDesc(sender.getId())).hasSize(ledgerEntriesAfterFour);

        // Verify REQUIRES_NEW committed BLOCKED audit rows & escalated Subjective Logic disbelief -> LIMIT_REDUCED
        long blockedEvents = auditEventRepository.countByAccountIdAndDecision(sender.getId(), FraudDecision.BLOCKED);
        assertThat(blockedEvents).isEqualTo(2L);

        AccountRiskProfile profile = riskProfileRepository.findById(sender.getId()).orElseThrow();
        assertThat(profile.getDisbelief()).isGreaterThanOrEqualTo(SubjectiveLogicTrustCalculator.LIMIT_REDUCED_THRESHOLD);
        assertThat(profile.getSanctionTier()).isEqualTo(SanctionTier.LIMIT_REDUCED);
        assertThat(profile.getSanctionUntil()).isNotNull();
        assertThat(profile.getBelief().add(profile.getDisbelief()).add(profile.getUncertainty()))
                .isEqualByComparingTo(BigDecimal.ONE);

        // Verify admin audit query API returns the BLOCKED events
        ResponseEntity<String> auditResp = restTemplate.getForEntity(
                "/api/v1/audit/fraud-events?accountId=" + sender.getId() + "&decision=BLOCKED",
                String.class
        );
        assertThat(auditResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(auditResp.getBody()).contains(RapidBurstVelocityRule.RULE_CODE);
    }

    @Test
    void changingRuleThresholdInDatabaseTakesEffectImmediatelyWithoutRedeploy() {
        Account sender = seedFundedWallet("FRAUD_DYN_A_" + shortId(), 500_000L);
        Account receiver = seedEmptyWallet("FRAUD_DYN_B_" + shortId());

        FraudRuleConfig dailyRule = ruleConfigRepository.findById(DailyOutflowLimitRule.RULE_CODE).orElseThrow();
        long originalThreshold = dailyRule.getThresholdValue();

        try {
            // Lower DAILY_OUTFLOW_LIMIT in DB to 50,000 paisa (500 BDT)
            dailyRule.setThresholdValue(50_000L);
            ruleConfigRepository.saveAndFlush(dailyRule);

            // 60,000 paisa transfer is immediately blocked without restarting or changing code
            assertThatThrownBy(() -> ledgerTransferService.executeTransfer(
                    sender.getId(), receiver.getId(), 60_000L, null, "exceeds dynamic limit"
            )).isInstanceOf(FraudBlockedException.class);

            assertThat(accountRepository.findById(sender.getId()).orElseThrow().getBalanceMinor()).isEqualTo(500_000L);

            // Raise DAILY_OUTFLOW_LIMIT back up -> transfer now succeeds immediately
            dailyRule.setThresholdValue(500_000L);
            ruleConfigRepository.saveAndFlush(dailyRule);

            ledgerTransferService.executeTransfer(sender.getId(), receiver.getId(), 60_000L, null, "within raised limit");
            assertThat(accountRepository.findById(sender.getId()).orElseThrow().getBalanceMinor()).isEqualTo(440_000L);
        } finally {
            dailyRule.setThresholdValue(originalThreshold);
            ruleConfigRepository.saveAndFlush(dailyRule);
        }
    }

    private Account seedFundedWallet(String code, long amountMinor) {
        Account wallet = accountService.createAccount(code, AccountType.USER_WALLET);
        ledgerTransferService.executeCashIn(wallet.getId(), amountMinor, null, "Test seed");
        return accountRepository.findById(wallet.getId()).orElseThrow();
    }

    private Account seedEmptyWallet(String code) {
        return accountService.createAccount(code, AccountType.USER_WALLET);
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
