package com.mfs.wallet.idempotency;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.api.dto.TransferRequest;
import com.mfs.wallet.domain.entity.Account;
import com.mfs.wallet.domain.entity.IdempotencyKey;
import com.mfs.wallet.domain.enums.AccountType;
import com.mfs.wallet.domain.enums.IdempotencyStatus;
import com.mfs.wallet.repository.AccountRepository;
import com.mfs.wallet.repository.IdempotencyKeyRepository;
import com.mfs.wallet.repository.JournalTransactionRepository;
import com.mfs.wallet.service.AccountService;
import com.mfs.wallet.service.LedgerTransferService;
import com.mfs.wallet.service.PostedTransactionResult;
import com.mfs.wallet.support.AbstractMySqlIntegrationTest;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.client.TestRestTemplate;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

import java.time.Instant;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class IdempotencyIntegrationTest extends AbstractMySqlIntegrationTest {

    @Autowired
    private TestRestTemplate restTemplate;
    @Autowired
    private AccountService accountService;
    @Autowired
    private LedgerTransferService ledgerTransferService;
    @Autowired
    private AccountRepository accountRepository;
    @Autowired
    private JournalTransactionRepository journalTransactionRepository;
    @Autowired
    private IdempotencyKeyRepository idempotencyKeyRepository;
    @Autowired
    private RequestFingerprintService fingerprintService;
    @Autowired
    private IdempotencyKeyReaper reaper;
    @Autowired
    private ObjectMapper objectMapper;

    @Test
    void missingIdempotencyKeyReturns400BadRequest() {
        Account a = seedFundedWallet("IDEM_MISSING_A_" + shortId(), 50_000L);
        Account b = seedEmptyWallet("IDEM_MISSING_B_" + shortId());

        TransferRequest request = new TransferRequest(a.getId(), b.getId(), 10_000L, null, "no key");
        ResponseEntity<String> response = restTemplate.postForEntity("/api/v1/transfers", request, String.class);

        assertThat(response.getStatusCode()).isEqualTo(HttpStatus.BAD_REQUEST);
        assertThat(accountRepository.findById(a.getId()).orElseThrow().getBalanceMinor()).isEqualTo(50_000L);
    }

    @Test
    void sequentialRetryReturnsIdenticalReceiptAndReplayedHeader() throws Exception {
        Account a = seedFundedWallet("IDEM_SEQ_A_" + shortId(), 100_000L);
        Account b = seedEmptyWallet("IDEM_SEQ_B_" + shortId());

        String key = UUID.randomUUID().toString();
        TransferRequest req = new TransferRequest(a.getId(), b.getId(), 15_000L, null, "sequential retry");

        ResponseEntity<String> first = postTransfer(key, req);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(first.getHeaders().getFirst(IdempotencyHeaders.IDEMPOTENCY_REPLAYED)).isNull();

        ResponseEntity<String> second = postTransfer(key, req);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(second.getHeaders().getFirst(IdempotencyHeaders.IDEMPOTENCY_REPLAYED)).isEqualTo("true");

        JsonNode firstJson = objectMapper.readTree(first.getBody());
        JsonNode secondJson = objectMapper.readTree(second.getBody());
        assertThat(secondJson.get("id").asLong()).isEqualTo(firstJson.get("id").asLong());
        assertThat(secondJson).isEqualTo(firstJson);

        assertThat(accountRepository.findById(a.getId()).orElseThrow().getBalanceMinor()).isEqualTo(85_000L);
        assertThat(accountRepository.findById(b.getId()).orElseThrow().getBalanceMinor()).isEqualTo(15_000L);
    }

    @Test
    void tenConcurrentRetriesWithSameKeyProduceExactlyOneLedgerTransaction() throws Exception {
        Account a = seedFundedWallet("IDEM_CONC_A_" + shortId(), 100_000L);
        Account b = seedEmptyWallet("IDEM_CONC_B_" + shortId());

        long txnCountBefore = journalTransactionRepository.count();
        String key = UUID.randomUUID().toString();
        TransferRequest req = new TransferRequest(a.getId(), b.getId(), 10_000L, null, "concurrent storm");

        int threads = 10;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch allReady = new CountDownLatch(threads);
        CountDownLatch fire = new CountDownLatch(1);
        List<Future<ResponseEntity<String>>> futures = new ArrayList<>(threads);

        try {
            for (int i = 0; i < threads; i++) {
                futures.add(pool.submit(() -> {
                    allReady.countDown();
                    fire.await(10, TimeUnit.SECONDS);
                    return postTransfer(key, req);
                }));
            }
            assertThat(allReady.await(10, TimeUnit.SECONDS)).isTrue();
            fire.countDown();

            List<ResponseEntity<String>> responses = new ArrayList<>(threads);
            for (Future<ResponseEntity<String>> f : futures) {
                responses.add(f.get(30, TimeUnit.SECONDS));
            }

            List<ResponseEntity<String>> okResponses = responses.stream()
                    .filter(r -> r.getStatusCode() == HttpStatus.OK)
                    .toList();
            List<ResponseEntity<String>> conflictResponses = responses.stream()
                    .filter(r -> r.getStatusCode() == HttpStatus.CONFLICT)
                    .toList();

            assertThat(okResponses).isNotEmpty();
            assertThat(okResponses.size() + conflictResponses.size()).isEqualTo(threads);
            for (ResponseEntity<String> conflict : conflictResponses) {
                assertThat(conflict.getHeaders().getFirst(HttpHeaders.RETRY_AFTER)).isEqualTo("2");
            }

            Set<Long> distinctTxnIds = okResponses.stream()
                    .map(r -> {
                        try {
                            return objectMapper.readTree(r.getBody()).get("id").asLong();
                        } catch (Exception e) {
                            throw new RuntimeException(e);
                        }
                    })
                    .collect(Collectors.toSet());
            assertThat(distinctTxnIds).hasSize(1);

            assertThat(journalTransactionRepository.count() - txnCountBefore).isEqualTo(1L);
            assertThat(accountRepository.findById(a.getId()).orElseThrow().getBalanceMinor()).isEqualTo(90_000L);
            assertThat(accountRepository.findById(b.getId()).orElseThrow().getBalanceMinor()).isEqualTo(10_000L);
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void sameKeyWithAlteredAmountReturns422WithoutTouchingLedger() {
        Account a = seedFundedWallet("IDEM_MISMATCH_A_" + shortId(), 100_000L);
        Account b = seedEmptyWallet("IDEM_MISMATCH_B_" + shortId());

        String key = UUID.randomUUID().toString();
        TransferRequest original = new TransferRequest(a.getId(), b.getId(), 10_000L, null, "original");
        TransferRequest altered = new TransferRequest(a.getId(), b.getId(), 25_000L, null, "original");

        ResponseEntity<String> first = postTransfer(key, original);
        assertThat(first.getStatusCode()).isEqualTo(HttpStatus.OK);

        ResponseEntity<String> second = postTransfer(key, altered);
        assertThat(second.getStatusCode()).isEqualTo(HttpStatus.UNPROCESSABLE_ENTITY);
        assertThat(second.getBody()).contains("IDEMPOTENCY_KEY_PAYLOAD_MISMATCH");

        // Balance reflects ONLY the first transfer
        assertThat(accountRepository.findById(a.getId()).orElseThrow().getBalanceMinor()).isEqualTo(90_000L);
        assertThat(accountRepository.findById(b.getId()).orElseThrow().getBalanceMinor()).isEqualTo(10_000L);
    }

    @Test
    void expiredLeaseCrashRecoveryReclaimsUncommittedAndReplaysCommitted() throws Exception {
        Account a = seedFundedWallet("IDEM_CRASH_A_" + shortId(), 100_000L);
        Account b = seedEmptyWallet("IDEM_CRASH_B_" + shortId());

        // Case 1: Worker crashed BEFORE Phase 2 committed (IN_PROGRESS, locked_until in past, transaction_id = NULL)
        String keyUncommitted = UUID.randomUUID().toString();
        TransferRequest req1 = new TransferRequest(a.getId(), b.getId(), 12_000L, null, "crash uncommitted");
        String hash1 = fingerprintService.fingerprint("POST", "/api/v1/transfers", req1);

        Instant expiredLease = Instant.now().minusSeconds(60).truncatedTo(ChronoUnit.SECONDS);
        Instant futureExpiry = Instant.now().plus(24, ChronoUnit.HOURS).truncatedTo(ChronoUnit.SECONDS);
        idempotencyKeyRepository.saveAndFlush(new IdempotencyKey(
                a.getId(), keyUncommitted, hash1, IdempotencyStatus.IN_PROGRESS, expiredLease, futureExpiry
        ));

        ResponseEntity<String> recovered1 = postTransfer(keyUncommitted, req1);
        assertThat(recovered1.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(accountRepository.findById(a.getId()).orElseThrow().getBalanceMinor()).isEqualTo(88_000L);
        assertThat(accountRepository.findById(b.getId()).orElseThrow().getBalanceMinor()).isEqualTo(12_000L);

        IdempotencyKey finalized1 = idempotencyKeyRepository
                .findByActorIdAndIdempotencyKey(a.getId(), keyUncommitted).orElseThrow();
        assertThat(finalized1.getStatus()).isEqualTo(IdempotencyStatus.COMPLETED);
        assertThat(finalized1.getTransactionId()).isNotNull();

        // Case 2: Abandoned IN_PROGRESS row whose transaction_id was already committed -> finalize & replay without double charge
        String keyCommitted = UUID.randomUUID().toString();
        TransferRequest req2 = new TransferRequest(a.getId(), b.getId(), 8_000L, null, "crash committed");
        String hash2 = fingerprintService.fingerprint("POST", "/api/v1/transfers", req2);
        PostedTransactionResult committedTxn = ledgerTransferService.executeTransfer(
                a.getId(), b.getId(), 8_000L, null, "already committed"
        );
        IdempotencyKey staleCommittedRow = new IdempotencyKey(
                a.getId(), keyCommitted, hash2, IdempotencyStatus.IN_PROGRESS, expiredLease, futureExpiry
        );
        // Simulate transaction_id linked while status was still IN_PROGRESS
        org.springframework.test.util.ReflectionTestUtils.setField(
                staleCommittedRow, "transactionId", committedTxn.transaction().getId()
        );
        idempotencyKeyRepository.saveAndFlush(staleCommittedRow);

        ResponseEntity<String> recovered2 = postTransfer(keyCommitted, req2);
        assertThat(recovered2.getStatusCode()).isEqualTo(HttpStatus.OK);
        assertThat(recovered2.getHeaders().getFirst(IdempotencyHeaders.IDEMPOTENCY_REPLAYED)).isEqualTo("true");
        assertThat(objectMapper.readTree(recovered2.getBody()).get("id").asLong())
                .isEqualTo(committedTxn.transaction().getId());

        // Balance reflects 100_000 - 12_000 - 8_000 = 80_000 (zero double charge!)
        assertThat(accountRepository.findById(a.getId()).orElseThrow().getBalanceMinor()).isEqualTo(80_000L);

        // Verify batched reaper cleans up expired rows
        String expiredKey = UUID.randomUUID().toString();
        idempotencyKeyRepository.saveAndFlush(new IdempotencyKey(
                a.getId(), expiredKey, hash2, IdempotencyStatus.COMPLETED, expiredLease, expiredLease
        ));
        int reaped = reaper.reapExpiredKeys(Instant.now());
        assertThat(reaped).isGreaterThanOrEqualTo(1);
        assertThat(idempotencyKeyRepository.findByActorIdAndIdempotencyKey(a.getId(), expiredKey)).isEmpty();
    }

    private ResponseEntity<String> postTransfer(String idempotencyKey, TransferRequest request) {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        headers.set(IdempotencyHeaders.IDEMPOTENCY_KEY, idempotencyKey);
        return restTemplate.postForEntity("/api/v1/transfers", new HttpEntity<>(request, headers), String.class);
    }

    private Account seedFundedWallet(String code, long amountMinor) {
        Account wallet = accountService.createAccount(code, AccountType.USER_WALLET);
        ledgerTransferService.executeCashIn(wallet.getId(), amountMinor, null, "Test seed cash-in");
        return accountRepository.findById(wallet.getId()).orElseThrow();
    }

    private Account seedEmptyWallet(String code) {
        return accountService.createAccount(code, AccountType.USER_WALLET);
    }

    private String shortId() {
        return UUID.randomUUID().toString().substring(0, 8);
    }
}
