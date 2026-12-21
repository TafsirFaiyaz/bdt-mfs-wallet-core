package com.mfs.wallet.reconciliation;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.api.dto.DailySettlementReport;
import com.mfs.wallet.api.dto.TopAccountVolumeRow;
import com.mfs.wallet.api.dto.TransactionSummaryRow;
import com.mfs.wallet.domain.entity.Account;
import com.mfs.wallet.domain.entity.ReconciliationRun;
import com.mfs.wallet.domain.enums.AccountType;
import com.mfs.wallet.domain.enums.ReconciliationStatus;
import com.mfs.wallet.service.AccountService;
import com.mfs.wallet.service.LedgerTransferService;
import com.mfs.wallet.service.PostedTransactionResult;
import com.mfs.wallet.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.support.GeneratedKeyHolder;
import org.springframework.jdbc.support.KeyHolder;

import java.sql.PreparedStatement;
import java.sql.Statement;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ReconciliationAndReportingIntegrationTest extends AbstractMySqlIntegrationTest {

    @Autowired
    private AccountService accountService;
    @Autowired
    private LedgerTransferService ledgerTransferService;
    @Autowired
    private ReconciliationService reconciliationService;
    @Autowired
    private ReportingService reportingService;
    @Autowired
    private JdbcTemplate jdbcTemplate;
    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void cleanMixedTrafficPassesAllThreeReconciliationInvariantsAndReportsAccurately() {
        Account userA = accountService.createAccount("REC_USER_A_" + shortId(), AccountType.USER_WALLET);
        Account userB = accountService.createAccount("REC_USER_B_" + shortId(), AccountType.USER_WALLET);
        Account merchant = accountService.createAccount("REC_MERCH_" + shortId(), AccountType.MERCHANT_WALLET);

        // 1. CASH_IN 200,000 paisa (2,000 BDT)
        ledgerTransferService.executeCashIn(userA.getId(), 200_000L, null, "Cash-in seed");
        // 2. P2P_TRANSFER 30,000 paisa A -> B
        ledgerTransferService.executeTransfer(userA.getId(), userB.getId(), 30_000L, null, "P2P transfer");
        // 3. P2P_TRANSFER 10,000 paisa A -> B followed by REVERSAL
        PostedTransactionResult toReverse = ledgerTransferService.executeTransfer(
                userA.getId(), userB.getId(), 10_000L, null, "P2P to reverse"
        );
        ledgerTransferService.reverseTransaction(toReverse.transaction().getId(), "User requested reversal");
        // 4. MERCHANT_PAYMENT 50,000 paisa with 500 paisa fee -> merchant 49,500, fee 500
        ledgerTransferService.executeMerchantPayment(
                userA.getId(), merchant.getId(), 50_000L, 500L, null, "Merchant order"
        );

        // Run reconciliation via REST endpoint
        ResponseEntity<String> recResp = restTemplate.postForEntity("/api/v1/reconciliation/run", null, String.class);
        assertThat(recResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(recResp.getBody()).contains("\"status\":\"PASSED\"");

        ReconciliationRun run = reconciliationService.runReconciliation();
        assertThat(run.getStatus()).isEqualTo(ReconciliationStatus.PASSED);
        assertThat(run.getTotalDebitsMinor()).isEqualTo(run.getTotalCreditsMinor());
        assertThat(run.getUnbalancedTxnCount()).isZero();
        assertThat(run.getDriftedAccountCount()).isZero();
        assertThat(run.getNegativeWalletCount()).isZero();

        // Verify SQL Reporting Queries
        Instant from = Instant.now().minus(1, ChronoUnit.HOURS);
        Instant to = Instant.now().plus(1, ChronoUnit.MINUTES);

        List<TransactionSummaryRow> summary = reportingService.getTransactionSummary(from, to);
        assertThat(summary).isNotEmpty();
        assertThat(summary).anyMatch(r -> "CASH_IN".equals(r.txnType()) && "POSTED".equals(r.status()));
        assertThat(summary).anyMatch(r -> "MERCHANT_PAYMENT".equals(r.txnType()) && "POSTED".equals(r.status()));
        assertThat(summary).anyMatch(r -> "REVERSAL".equals(r.txnType()) && "POSTED".equals(r.status()));

        DailySettlementReport settlement = reportingService.getDailySettlement(LocalDate.now(ZoneOffset.UTC));
        assertThat(settlement.netCashInMinor()).isGreaterThanOrEqualTo(200_000L);
        assertThat(settlement.netMerchantSettlementMinor()).isGreaterThanOrEqualTo(49_500L);
        assertThat(settlement.netFeeRevenueMinor()).isGreaterThanOrEqualTo(500L);
        assertThat(settlement.reversalTxnCount()).isGreaterThanOrEqualTo(1L);

        List<TopAccountVolumeRow> topAccounts = reportingService.getTopAccounts(from, to, 10);
        assertThat(topAccounts).isNotEmpty();
        assertThat(topAccounts).anyMatch(row -> row.accountId() == userA.getId());
    }

    @Test
    void faultInjectionDetectsCorruptedCachedBalanceAndUnbalancedEntryAndRecordsFailed() throws Exception {
        Account victim = accountService.createAccount("REC_FAULT_A_" + shortId(), AccountType.USER_WALLET);
        ledgerTransferService.executeCashIn(victim.getId(), 100_000L, null, "Initial funding");

        // --- Fault Injection 1: Deliberately corrupt cached balance_minor directly via JDBC ---
        jdbcTemplate.update("UPDATE accounts SET balance_minor = balance_minor + 777 WHERE id = ?", victim.getId());
        try {
            ReconciliationRun driftedRun = reconciliationService.runReconciliation();
            assertThat(driftedRun.getStatus()).isEqualTo(ReconciliationStatus.FAILED);
            assertThat(driftedRun.getDriftedAccountCount()).isGreaterThanOrEqualTo(1);

            JsonNode details = objectMapper.readTree(driftedRun.getDiscrepancyDetails());
            boolean foundVictim = false;
            for (JsonNode node : details.get("driftedAccounts")) {
                if (node.get("accountId").asLong() == victim.getId() && node.get("driftMinor").asLong() == 777L) {
                    foundVictim = true;
                }
            }
            assertThat(foundVictim).isTrue();
        } finally {
            // Restore cached balance so singleton MySQL container returns to clean state
            jdbcTemplate.update("UPDATE accounts SET balance_minor = balance_minor - 777 WHERE id = ?", victim.getId());
        }

        // --- Fault Injection 2: Insert a single-leg unbalanced POSTED transaction via JDBC ---
        String badRef = UUID.randomUUID().toString();
        KeyHolder keyHolder = new GeneratedKeyHolder();
        jdbcTemplate.update(conn -> {
            PreparedStatement ps = conn.prepareStatement(
                    "INSERT INTO journal_transactions (reference_id, txn_type, status, reversal_of_id, description, value_date) "
                            + "VALUES (?, 'P2P_TRANSFER', 'POSTED', NULL, 'Injected unbalanced fault', CURRENT_DATE())",
                    Statement.RETURN_GENERATED_KEYS
            );
            ps.setString(1, badRef);
            return ps;
        }, keyHolder);
        long badTxnId = keyHolder.getKey().longValue();

        jdbcTemplate.update(
                "INSERT INTO ledger_entries (transaction_id, account_id, direction, amount_minor, balance_after_minor) "
                        + "VALUES (?, ?, 'DEBIT', 5000, 95000)",
                badTxnId, victim.getId()
        );

        try {
            ReconciliationRun unbalancedRun = reconciliationService.runReconciliation();
            assertThat(unbalancedRun.getStatus()).isEqualTo(ReconciliationStatus.FAILED);
            assertThat(unbalancedRun.getUnbalancedTxnCount()).isGreaterThanOrEqualTo(1);
            assertThat(unbalancedRun.getTotalDebitsMinor()).isNotEqualTo(unbalancedRun.getTotalCreditsMinor());

            JsonNode details = objectMapper.readTree(unbalancedRun.getDiscrepancyDetails());
            boolean foundBadTxn = false;
            for (JsonNode node : details.get("unbalancedTransactions")) {
                if (node.get("transactionId").asLong() == badTxnId) {
                    foundBadTxn = true;
                }
            }
            assertThat(foundBadTxn).isTrue();
        } finally {
            // Balance the injected fault with an offsetting CREDIT leg on the same victim account
            // so the singleton MySQL container stays 100% balanced for all subsequent test classes.
            jdbcTemplate.update(
                    "INSERT INTO ledger_entries (transaction_id, account_id, direction, amount_minor, balance_after_minor) "
                            + "VALUES (?, ?, 'CREDIT', 5000, 100000)",
                    badTxnId, victim.getId()
            );
        }

        // Confirm ledger is back to PASSED after remediation
        assertThat(reconciliationService.runReconciliation().getStatus()).isEqualTo(ReconciliationStatus.PASSED);
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
