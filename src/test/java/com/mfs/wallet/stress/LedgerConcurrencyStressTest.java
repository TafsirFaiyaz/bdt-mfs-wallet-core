package com.mfs.wallet.stress;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.api.dto.TransferRequest;
import com.mfs.wallet.domain.entity.Account;
import com.mfs.wallet.domain.entity.FraudRuleConfig;
import com.mfs.wallet.domain.entity.ReconciliationRun;
import com.mfs.wallet.domain.enums.AccountType;
import com.mfs.wallet.domain.enums.FraudDecision;
import com.mfs.wallet.domain.enums.ReconciliationStatus;
import com.mfs.wallet.fraud.rules.DailyOutflowLimitRule;
import com.mfs.wallet.fraud.rules.HighAmountAnomalyRule;
import com.mfs.wallet.fraud.rules.NewRecipientSpikeRule;
import com.mfs.wallet.fraud.rules.RapidBurstVelocityRule;
import com.mfs.wallet.fraud.rules.StructuringSmurfingRule;
import com.mfs.wallet.idempotency.IdempotencyHeaders;
import com.mfs.wallet.reconciliation.ReconciliationService;
import com.mfs.wallet.repository.AccountRepository;
import com.mfs.wallet.repository.FraudAuditEventRepository;
import com.mfs.wallet.repository.FraudRuleConfigRepository;
import com.mfs.wallet.repository.JournalTransactionRepository;
import com.mfs.wallet.repository.LedgerEntryRepository;
import com.mfs.wallet.service.AccountService;
import com.mfs.wallet.service.LedgerTransferService;
import com.mfs.wallet.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.MethodOrderer;
import org.junit.jupiter.api.Order;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.api.TestMethodOrder;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * Production concurrency verification suite executed against a real singleton
 * MySQL 8.0 Testcontainers instance (never H2) with Flyway V1–V4 applied and
 * HikariCP sized ({@code maximumPoolSize = 120 >= 60}) so connection starvation
 * never masks genuine InnoDB lock contention.
 *
 * <p>Uses dual {@link CountDownLatch} barriers ({@code allThreadsReady} +
 * {@code fireSimultaneously}) across 50 threads to verify:
 * <ol>
 *   <li>Zero overdrafts under 50x simultaneous contention</li>
 *   <li>Zero deadlocks under bidirectional {@code A <-> B} torture</li>
 *   <li>Zero duplicate charges under a 50-thread Idempotency-Key storm</li>
 *   <li>Zero ledger rows + durable {@code BLOCKED} audit commits under fraud bursts</li>
 * </ol>
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
@TestMethodOrder(MethodOrderer.OrderAnnotation.class)
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class LedgerConcurrencyStressTest extends AbstractMySqlIntegrationTest {

    private static final int STRESS_THREADS = 50;

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private AccountService accountService;
    @Autowired
    private LedgerTransferService ledgerTransferService;
    @Autowired
    private ReconciliationService reconciliationService;
    @Autowired
    private AccountRepository accountRepository;
    @Autowired
    private JournalTransactionRepository journalTransactionRepository;
    @Autowired
    private LedgerEntryRepository ledgerEntryRepository;
    @Autowired
    private FraudRuleConfigRepository fraudRuleConfigRepository;
    @Autowired
    private FraudAuditEventRepository fraudAuditEventRepository;
    @Autowired
    private ObjectMapper objectMapper;

    private final List<BenchmarkRow> benchmarkRows = new CopyOnWriteArrayList<>();

    private record BenchmarkRow(
            String scenario,
            int threads,
            int successes,
            int expectedRejections,
            int unexpectedErrors,
            long elapsedMs,
            ReconciliationStatus reconciliationStatus
    ) {
    }

    /**
     * Test 1 — Overdraft Prevention (50 vs. 1,000 BDT):
     * Seed Wallet A = 100,000 paisa (1,000 BDT), Wallet B = 0.
     * Fire 50 simultaneous transfers of 10,000 paisa (100 BDT) each with unique Idempotency-Keys.
     */
    @Test
    @Order(1)
    void test1_overdraftPrevention_50SimultaneousTransfersAgainst1000Bdt() throws Exception {
        Account walletA = seedFundedWallet("STRESS_OD_A_" + shortId(), 100_000L);
        Account walletB = seedEmptyWallet("STRESS_OD_B_" + shortId());

        Map<String, RuleSnapshot> savedRules = raiseVelocityLimitsTemporarily();
        long startNanos = System.nanoTime();
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger insufficientFundsCount = new AtomicInteger();
        AtomicInteger unexpectedErrorCount = new AtomicInteger();

        try {
            ExecutorService pool = Executors.newFixedThreadPool(STRESS_THREADS);
            CountDownLatch allThreadsReady = new CountDownLatch(STRESS_THREADS);
            CountDownLatch fireSimultaneously = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>(STRESS_THREADS);

            try {
                for (int i = 0; i < STRESS_THREADS; i++) {
                    final int idx = i;
                    futures.add(pool.submit(() -> {
                        try {
                            TransferRequest req = new TransferRequest(
                                    walletA.getId(), walletB.getId(), 10_000L, null, "overdraft-stress-" + idx
                            );
                            allThreadsReady.countDown();
                            fireSimultaneously.await(15, TimeUnit.SECONDS);

                            ResponseEntity<String> resp = postTransfer(UUID.randomUUID().toString(), req);
                            if (resp.getStatusCode() == HttpStatus.OK || resp.getStatusCode() == HttpStatus.CREATED) {
                                successCount.incrementAndGet();
                            } else if (resp.getStatusCode() == HttpStatus.UNPROCESSABLE_ENTITY
                                    && resp.getBody() != null
                                    && resp.getBody().contains("INSUFFICIENT_FUNDS")) {
                                insufficientFundsCount.incrementAndGet();
                            } else {
                                unexpectedErrorCount.incrementAndGet();
                            }
                        } catch (Exception ex) {
                            unexpectedErrorCount.incrementAndGet();
                        }
                    }));
                }

                assertThat(allThreadsReady.await(15, TimeUnit.SECONDS)).isTrue();
                fireSimultaneously.countDown();
                for (Future<?> f : futures) {
                    f.get(60, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }
        } finally {
            restoreFraudRules(savedRules);
        }

        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        ReconciliationRun recon = reconciliationService.runReconciliation();

        benchmarkRows.add(new BenchmarkRow(
                "1. Overdraft Prevention (50 x 100 BDT vs 1,000 BDT)",
                STRESS_THREADS,
                successCount.get(),
                insufficientFundsCount.get(),
                unexpectedErrorCount.get(),
                elapsedMs,
                recon.getStatus()
        ));

        Account finalA = accountRepository.findById(walletA.getId()).orElseThrow();
        Account finalB = accountRepository.findById(walletB.getId()).orElseThrow();

        assertThat(successCount.get()).isEqualTo(10);
        assertThat(insufficientFundsCount.get()).isEqualTo(40);
        assertThat(unexpectedErrorCount.get()).isZero();
        assertThat(finalA.getBalanceMinor()).isZero();
        assertThat(finalB.getBalanceMinor()).isEqualTo(100_000L);
        assertThat(recon.getStatus()).isEqualTo(ReconciliationStatus.PASSED);
    }

    /**
     * Test 2 — Bidirectional Deadlock Torture (A <-> B):
     * Seed Wallet A = 500,000 paisa, Wallet B = 500,000 paisa.
     * Fire 25 simultaneous A -> B (10 BDT) and 25 simultaneous B -> A (10 BDT) transfers.
     */
    @Test
    @Order(2)
    void test2_bidirectionalDeadlockTorture_25AtoBAnd25BtoA() throws Exception {
        Account walletA = seedFundedWallet("STRESS_DL_A_" + shortId(), 500_000L);
        Account walletB = seedFundedWallet("STRESS_DL_B_" + shortId(), 500_000L);

        Map<String, RuleSnapshot> savedRules = raiseVelocityLimitsTemporarily();
        long startNanos = System.nanoTime();
        AtomicInteger successCount = new AtomicInteger();
        AtomicInteger deadlockFailureCount = new AtomicInteger();
        AtomicInteger unexpectedErrorCount = new AtomicInteger();

        try {
            ExecutorService pool = Executors.newFixedThreadPool(STRESS_THREADS);
            CountDownLatch allThreadsReady = new CountDownLatch(STRESS_THREADS);
            CountDownLatch fireSimultaneously = new CountDownLatch(1);
            List<Future<?>> futures = new ArrayList<>(STRESS_THREADS);

            try {
                for (int i = 0; i < STRESS_THREADS; i++) {
                    final boolean aToB = (i % 2 == 0);
                    final long fromId = aToB ? walletA.getId() : walletB.getId();
                    final long toId = aToB ? walletB.getId() : walletA.getId();
                    final String label = (aToB ? "A->B-" : "B->A-") + i;

                    futures.add(pool.submit(() -> {
                        try {
                            TransferRequest req = new TransferRequest(fromId, toId, 1_000L, null, label);
                            allThreadsReady.countDown();
                            fireSimultaneously.await(15, TimeUnit.SECONDS);

                            ResponseEntity<String> resp = postTransfer(UUID.randomUUID().toString(), req);
                            if (resp.getStatusCode() == HttpStatus.OK || resp.getStatusCode() == HttpStatus.CREATED) {
                                successCount.incrementAndGet();
                            } else if (resp.getStatusCode() == HttpStatus.SERVICE_UNAVAILABLE
                                    || (resp.getBody() != null && resp.getBody().contains("LOCK_CONTENTION"))) {
                                deadlockFailureCount.incrementAndGet();
                            } else {
                                unexpectedErrorCount.incrementAndGet();
                            }
                        } catch (Exception ex) {
                            unexpectedErrorCount.incrementAndGet();
                        }
                    }));
                }

                assertThat(allThreadsReady.await(15, TimeUnit.SECONDS)).isTrue();
                fireSimultaneously.countDown();
                for (Future<?> f : futures) {
                    f.get(60, TimeUnit.SECONDS);
                }
            } finally {
                pool.shutdownNow();
            }
        } finally {
            restoreFraudRules(savedRules);
        }

        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        ReconciliationRun recon = reconciliationService.runReconciliation();

        benchmarkRows.add(new BenchmarkRow(
                "2. Bidirectional Deadlock Torture (25 A->B, 25 B->A)",
                STRESS_THREADS,
                successCount.get(),
                deadlockFailureCount.get(),
                unexpectedErrorCount.get(),
                elapsedMs,
                recon.getStatus()
        ));

        Account finalA = accountRepository.findById(walletA.getId()).orElseThrow();
        Account finalB = accountRepository.findById(walletB.getId()).orElseThrow();

        assertThat(successCount.get()).isEqualTo(50);
        assertThat(deadlockFailureCount.get()).isZero();
        assertThat(unexpectedErrorCount.get()).isZero();
        assertThat(finalA.getBalanceMinor() + finalB.getBalanceMinor()).isEqualTo(1_000_000L);
        assertThat(recon.getStatus()).isEqualTo(ReconciliationStatus.PASSED);
    }

    /**
     * Test 3 — Idempotency Storm (50 Duplicate Retries):
     * Fire 50 simultaneous requests with the EXACT same Idempotency-Key and payload (10,000 paisa A -> B).
     */
    @Test
    @Order(3)
    void test3_idempotencyStorm_50DuplicateRetriesProduceExactlyOneCharge() throws Exception {
        Account walletA = seedFundedWallet("STRESS_IDEM_A_" + shortId(), 500_000L);
        Account walletB = seedEmptyWallet("STRESS_IDEM_B_" + shortId());

        long txnCountBefore = journalTransactionRepository.count();
        String sharedIdempotencyKey = UUID.randomUUID().toString();
        TransferRequest sharedPayload = new TransferRequest(
                walletA.getId(), walletB.getId(), 10_000L, null, "idempotency-storm"
        );

        long startNanos = System.nanoTime();
        AtomicInteger okCount = new AtomicInteger();
        AtomicInteger conflictCount = new AtomicInteger();
        AtomicInteger unexpectedErrorCount = new AtomicInteger();
        List<Long> returnedTxnIds = new CopyOnWriteArrayList<>();

        ExecutorService pool = Executors.newFixedThreadPool(STRESS_THREADS);
        CountDownLatch allThreadsReady = new CountDownLatch(STRESS_THREADS);
        CountDownLatch fireSimultaneously = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>(STRESS_THREADS);

        try {
            for (int i = 0; i < STRESS_THREADS; i++) {
                futures.add(pool.submit(() -> {
                    try {
                        allThreadsReady.countDown();
                        fireSimultaneously.await(15, TimeUnit.SECONDS);

                        ResponseEntity<String> resp = postTransfer(sharedIdempotencyKey, sharedPayload);
                        if (resp.getStatusCode() == HttpStatus.OK || resp.getStatusCode() == HttpStatus.CREATED) {
                            okCount.incrementAndGet();
                            JsonNode body = objectMapper.readTree(resp.getBody());
                            returnedTxnIds.add(body.get("id").asLong());
                        } else if (resp.getStatusCode() == HttpStatus.CONFLICT) {
                            conflictCount.incrementAndGet();
                        } else {
                            unexpectedErrorCount.incrementAndGet();
                        }
                    } catch (Exception ex) {
                        unexpectedErrorCount.incrementAndGet();
                    }
                }));
            }

            assertThat(allThreadsReady.await(15, TimeUnit.SECONDS)).isTrue();
            fireSimultaneously.countDown();
            for (Future<?> f : futures) {
                f.get(60, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdownNow();
        }

        // Follow-up sequential retry MUST return 200 OK with Idempotency-Replayed: true and exact original txn ID
        ResponseEntity<String> replayResp = postTransfer(sharedIdempotencyKey, sharedPayload);
        assertThat(replayResp.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(replayResp.getHeaders().getFirst(IdempotencyHeaders.IDEMPOTENCY_REPLAYED)).isEqualTo("true");
        long replayedTxnId = objectMapper.readTree(replayResp.getBody()).get("id").asLong();

        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        ReconciliationRun recon = reconciliationService.runReconciliation();

        benchmarkRows.add(new BenchmarkRow(
                "3. Idempotency Storm (50 Duplicate Retries)",
                STRESS_THREADS,
                okCount.get(),
                conflictCount.get(),
                unexpectedErrorCount.get(),
                elapsedMs,
                recon.getStatus()
        ));

        Set<Long> uniqueTxnIds = returnedTxnIds.stream().collect(Collectors.toSet());
        assertThat(journalTransactionRepository.count() - txnCountBefore).isEqualTo(1L);
        assertThat(uniqueTxnIds).containsExactly(replayedTxnId);
        assertThat(okCount.get() + conflictCount.get()).isEqualTo(STRESS_THREADS);
        assertThat(unexpectedErrorCount.get()).isZero();
        assertThat(accountRepository.findById(walletA.getId()).orElseThrow().getBalanceMinor()).isEqualTo(490_000L);
        assertThat(accountRepository.findById(walletB.getId()).orElseThrow().getBalanceMinor()).isEqualTo(10_000L);
        assertThat(recon.getStatus()).isEqualTo(ReconciliationStatus.PASSED);
    }

    /**
     * Test 4 — Fraud Burst & Rollback-Safe Audit:
     * Fire 10 rapid transfers exceeding the burst threshold (5 in 60s) and assert blocked transfers
     * produce zero ledger rows while committing BLOCKED rows in fraud_audit_events via REQUIRES_NEW.
     */
    @Test
    @Order(4)
    void test4_fraudBurstAndRollbackSafeAudit_10RapidTransfers() {
        Account walletA = seedFundedWallet("STRESS_FRAUD_A_" + shortId(), 500_000L);
        Account walletB = seedEmptyWallet("STRESS_FRAUD_B_" + shortId());

        long txnCountBefore = journalTransactionRepository.count();
        int initialEntriesA = ledgerEntryRepository.findByAccountIdOrderByIdDesc(walletA.getId()).size();
        int totalRequests = 10;

        long startNanos = System.nanoTime();
        int successCount = 0;
        int blockedCount = 0;
        int unexpectedErrorCount = 0;

        for (int i = 0; i < totalRequests; i++) {
            TransferRequest req = new TransferRequest(
                    walletA.getId(), walletB.getId(), 10_000L, null, "fraud-burst-" + i
            );
            ResponseEntity<String> resp = postTransfer(UUID.randomUUID().toString(), req);
            if (resp.getStatusCode() == HttpStatus.OK || resp.getStatusCode() == HttpStatus.CREATED) {
                successCount++;
            } else if (resp.getStatusCode() == HttpStatus.FORBIDDEN
                    && resp.getBody() != null
                    && resp.getBody().contains("FRAUD_BLOCKED")) {
                blockedCount++;
            } else {
                unexpectedErrorCount++;
            }
        }

        long elapsedMs = (System.nanoTime() - startNanos) / 1_000_000L;
        ReconciliationRun recon = reconciliationService.runReconciliation();

        benchmarkRows.add(new BenchmarkRow(
                "4. Fraud Burst & REQUIRES_NEW Audit (10 Rapid Transfers)",
                1,
                successCount,
                blockedCount,
                unexpectedErrorCount,
                elapsedMs,
                recon.getStatus()
        ));

        // Default RAPID_BURST_VELOCITY threshold = 5 in 60s -> first 4 succeed, remaining 6 are BLOCKED
        assertThat(successCount).isEqualTo(4);
        assertThat(blockedCount).isEqualTo(6);
        assertThat(unexpectedErrorCount).isZero();

        // Blocked transfers produced ZERO rows in journal_transactions and ledger_entries
        assertThat(journalTransactionRepository.count() - txnCountBefore).isEqualTo(successCount);
        int finalEntriesA = ledgerEntryRepository.findByAccountIdOrderByIdDesc(walletA.getId()).size();
        assertThat(finalEntriesA - initialEntriesA).isEqualTo(successCount);
        assertThat(accountRepository.findById(walletA.getId()).orElseThrow().getBalanceMinor())
                .isEqualTo(500_000L - (successCount * 10_000L));

        // REQUIRES_NEW durably committed all 6 BLOCKED rows in fraud_audit_events despite ledger rollback
        long committedBlockedAuditRows = fraudAuditEventRepository
                .countByAccountIdAndDecision(walletA.getId(), FraudDecision.BLOCKED);
        assertThat(committedBlockedAuditRows).isEqualTo(blockedCount);
        assertThat(recon.getStatus()).isEqualTo(ReconciliationStatus.PASSED);
    }

    @AfterAll
    void printStructuredBenchmarkTable() {
        System.out.println();
        System.out.println("==============================================================================================================");
        System.out.println(" MFS WALLET CORE — MYSQL 8.0 TESTCONTAINERS CONCURRENCY STRESS BENCHMARK SUMMARY");
        System.out.println("==============================================================================================================");
        System.out.printf("| %-56s | %7s | %9s | %18s | %17s | %10s | %14s |%n",
                "Scenario", "Threads", "Successes", "Expected Rejects", "Unexpected Errors", "Elapsed ms", "Reconciliation");
        System.out.println("|----------------------------------------------------------|---------|-----------|--------------------|-------------------|------------|----------------|");
        for (BenchmarkRow row : benchmarkRows) {
            System.out.printf("| %-56s | %7d | %9d | %18d | %17d | %10d | %14s |%n",
                    row.scenario(),
                    row.threads(),
                    row.successes(),
                    row.expectedRejections(),
                    row.unexpectedErrors(),
                    row.elapsedMs(),
                    row.reconciliationStatus());
        }
        System.out.println("==============================================================================================================");
        System.out.println();
    }

    private ResponseEntity<String> postTransfer(String idempotencyKey, TransferRequest request) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(IdempotencyHeaders.IDEMPOTENCY_KEY, idempotencyKey);
        return restTemplate.postForEntity("/api/v1/transfers", new HttpEntity<>(request, headers), String.class);
    }

    private Account seedFundedWallet(String code, long amountMinor) {
        Account wallet = accountService.createAccount(code, AccountType.USER_WALLET);
        ledgerTransferService.executeCashIn(wallet.getId(), amountMinor, null, "Stress test seed");
        return accountRepository.findById(wallet.getId()).orElseThrow();
    }

    private Account seedEmptyWallet(String code) {
        return accountService.createAccount(code, AccountType.USER_WALLET);
    }

    private Map<String, RuleSnapshot> raiseVelocityLimitsTemporarily() {
        Map<String, RuleSnapshot> backup = new HashMap<>();
        List<String> rulesToRelax = List.of(
                RapidBurstVelocityRule.RULE_CODE,
                DailyOutflowLimitRule.RULE_CODE,
                StructuringSmurfingRule.RULE_CODE,
                HighAmountAnomalyRule.RULE_CODE,
                NewRecipientSpikeRule.RULE_CODE
        );
        for (String code : rulesToRelax) {
            fraudRuleConfigRepository.findById(code).ifPresent(cfg -> {
                backup.put(code, new RuleSnapshot(cfg.isEnabled(), cfg.getThresholdValue()));
                cfg.setThresholdValue(1_000_000_000L);
                cfg.setEnabled(false);
                fraudRuleConfigRepository.saveAndFlush(cfg);
            });
        }
        return backup;
    }

    private void restoreFraudRules(Map<String, RuleSnapshot> backup) {
        for (Map.Entry<String, RuleSnapshot> entry : backup.entrySet()) {
            fraudRuleConfigRepository.findById(entry.getKey()).ifPresent(cfg -> {
                cfg.setEnabled(entry.getValue().enabled());
                cfg.setThresholdValue(entry.getValue().thresholdValue());
                fraudRuleConfigRepository.saveAndFlush(cfg);
            });
        }
    }

    private record RuleSnapshot(boolean enabled, long thresholdValue) {
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
