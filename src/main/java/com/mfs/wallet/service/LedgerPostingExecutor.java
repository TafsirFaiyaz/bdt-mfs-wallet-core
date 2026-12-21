package com.mfs.wallet.service;

import com.mfs.wallet.domain.entity.Account;
import com.mfs.wallet.domain.entity.JournalTransaction;
import com.mfs.wallet.domain.entity.LedgerEntry;
import com.mfs.wallet.domain.enums.AccountStatus;
import com.mfs.wallet.domain.enums.TransactionStatus;
import com.mfs.wallet.domain.enums.TransactionType;
import com.mfs.wallet.exception.AccountFrozenException;
import com.mfs.wallet.exception.AccountNotFoundException;
import com.mfs.wallet.exception.AlreadyReversedException;
import com.mfs.wallet.exception.InvalidTransactionException;
import com.mfs.wallet.exception.TransactionNotFoundException;
import com.mfs.wallet.repository.AccountRepository;
import com.mfs.wallet.repository.JournalTransactionRepository;
import com.mfs.wallet.repository.LedgerEntryRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;

/**
 * Transactional posting core executing every ledger mutation inside a single
 * {@code @Transactional(isolation = Isolation.READ_COMMITTED)} boundary with
 * strictly ascending primary-key account lock ordering.
 */
@Component
public class LedgerPostingExecutor {

    private final AccountRepository accountRepository;
    private final JournalTransactionRepository journalTransactionRepository;
    private final LedgerEntryRepository ledgerEntryRepository;

    public LedgerPostingExecutor(
            AccountRepository accountRepository,
            JournalTransactionRepository journalTransactionRepository,
            LedgerEntryRepository ledgerEntryRepository
    ) {
        this.accountRepository = accountRepository;
        this.journalTransactionRepository = journalTransactionRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PostedTransactionResult postBalancedTransaction(
            TransactionType txnType,
            String referenceId,
            String description,
            List<LedgerLeg> legs,
            Consumer<Map<Long, Account>> domainValidator
    ) {
        return postBalancedTransaction(txnType, referenceId, description, legs, domainValidator, null);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PostedTransactionResult postBalancedTransaction(
            TransactionType txnType,
            String referenceId,
            String description,
            List<LedgerLeg> legs,
            Consumer<Map<Long, Account>> domainValidator,
            Consumer<String> prePostingRiskHook
    ) {
        validateBalancedLegs(legs);
        String resolvedReferenceId = resolveReferenceId(referenceId);

        // 1. Collect all participating account IDs, deduplicate, sort ascending (id1 < id2 < ...),
        //    and acquire InnoDB record X-locks in a single deterministic query.
        Map<Long, Account> lockedAccounts = lockAccountsDeterministically(legs);

        // 2. Validate account lifecycle status, currency, and operation-specific domain rules.
        validateAccountsActiveAndCurrency(lockedAccounts);
        if (domainValidator != null) {
            domainValidator.accept(lockedAccounts);
        }

        // 3. Apply entries to locked managed accounts first so insufficient-funds failures abort
        //    cleanly BEFORE fraud audit persistence or any INSERT to journal/ledger tables.
        List<Long> balancesAfter = applyLegsToAccounts(legs, lockedAccounts);

        // 4. Evaluate velocity/fraud rules (running AFTER account locking & validation, BEFORE posting).
        //    FraudAuditService commits inside REQUIRES_NEW so BLOCKED attempts stay audited even on rollback.
        if (prePostingRiskHook != null) {
            prePostingRiskHook.accept(resolvedReferenceId);
        }

        // 4. Insert the journal header and flush to verify unique constraints immediately.
        JournalTransaction transaction = new JournalTransaction(
                resolvedReferenceId,
                txnType,
                TransactionStatus.POSTED,
                null,
                description,
                LocalDate.now(ZoneOffset.UTC)
        );
        try {
            transaction = journalTransactionRepository.saveAndFlush(transaction);
        } catch (DataIntegrityViolationException ex) {
            throw translateConstraintViolation(ex, resolvedReferenceId, null);
        }

        // 5. Append immutable double-entry legs and flush account balance updates
        //    (exercising the DB CHECK constraint: allow_negative = TRUE OR balance_minor >= 0).
        List<LedgerEntry> entries = buildLedgerEntries(transaction.getId(), legs, balancesAfter);
        List<LedgerEntry> savedEntries = ledgerEntryRepository.saveAll(entries);
        accountRepository.saveAll(lockedAccounts.values());
        accountRepository.flush();

        return new PostedTransactionResult(transaction, savedEntries);
    }

    @Transactional(isolation = Isolation.READ_COMMITTED)
    public PostedTransactionResult executeReversal(Long originalTransactionId, String reason) {
        // Discover participating accounts from immutable ledger_entries first so we can lock
        // accounts in ascending ID order BEFORE locking journal_transactions.
        List<LedgerEntry> originalEntries = ledgerEntryRepository.findByTransactionIdOrderByIdAsc(originalTransactionId);
        if (originalEntries.isEmpty()) {
            journalTransactionRepository.findById(originalTransactionId)
                    .orElseThrow(() -> new TransactionNotFoundException(originalTransactionId));
            throw new InvalidTransactionException(
                    "EMPTY_TRANSACTION_ENTRIES",
                    "Transaction " + originalTransactionId + " has no ledger entries to reverse"
            );
        }

        List<LedgerLeg> invertedLegs = originalEntries.stream()
                .map(entry -> new LedgerLeg(
                        entry.getAccountId(),
                        entry.getDirection().opposite(),
                        entry.getAmountMinor()
                ))
                .toList();
        validateBalancedLegs(invertedLegs);

        // 1. Lock all participating accounts deterministically in ascending PK order.
        Map<Long, Account> lockedAccounts = lockAccountsDeterministically(invertedLegs);

        // 2. Lock the original journal transaction row (after account locks -> acyclic hierarchy).
        JournalTransaction original = journalTransactionRepository.findByIdForUpdate(originalTransactionId)
                .orElseThrow(() -> new TransactionNotFoundException(originalTransactionId));

        if (original.getTxnType() == TransactionType.REVERSAL) {
            throw new InvalidTransactionException(
                    "REVERSAL_OF_REVERSAL_NOT_ALLOWED",
                    "Cannot reverse a REVERSAL transaction: id=" + originalTransactionId
            );
        }
        if (original.getStatus() == TransactionStatus.REVERSED
                || journalTransactionRepository.existsByReversalOfId(originalTransactionId)) {
            throw new AlreadyReversedException(originalTransactionId);
        }
        if (original.getStatus() != TransactionStatus.POSTED) {
            throw new InvalidTransactionException(
                    "INVALID_TRANSACTION_STATUS",
                    "Only POSTED transactions can be reversed; current status=" + original.getStatus()
            );
        }

        // 3. Validate account states and apply opposite legs (checks sufficient funds on debited accounts).
        validateAccountsActiveAndCurrency(lockedAccounts);
        List<Long> balancesAfter = applyLegsToAccounts(invertedLegs, lockedAccounts);

        // 4. Insert compensating REVERSAL transaction linked via unique reversal_of_id.
        String reversalRefId = UUID.randomUUID().toString();
        String reversalDescription = (reason != null && !reason.isBlank())
                ? reason.trim()
                : "Reversal of transaction #" + original.getId();

        JournalTransaction reversalTxn = new JournalTransaction(
                reversalRefId,
                TransactionType.REVERSAL,
                TransactionStatus.POSTED,
                original.getId(),
                reversalDescription,
                LocalDate.now(ZoneOffset.UTC)
        );
        try {
            reversalTxn = journalTransactionRepository.saveAndFlush(reversalTxn);
        } catch (DataIntegrityViolationException ex) {
            throw translateConstraintViolation(ex, reversalRefId, originalTransactionId);
        }

        // 5. Mark original transaction REVERSED (ledger_entries remain untouched & immutable).
        original.markReversed();
        journalTransactionRepository.save(original);

        // 6. Append compensating immutable ledger entries and flush updated account balances.
        List<LedgerEntry> savedEntries = ledgerEntryRepository.saveAll(
                buildLedgerEntries(reversalTxn.getId(), invertedLegs, balancesAfter)
        );
        accountRepository.saveAll(lockedAccounts.values());
        accountRepository.flush();

        return new PostedTransactionResult(reversalTxn, savedEntries);
    }

    private Map<Long, Account> lockAccountsDeterministically(List<LedgerLeg> legs) {
        List<Long> sortedAccountIds = legs.stream()
                .map(LedgerLeg::accountId)
                .distinct()
                .sorted()
                .toList();

        List<Account> locked = accountRepository.findAllByIdInOrderByIdAscForUpdate(sortedAccountIds);
        Map<Long, Account> accountMap = new LinkedHashMap<>(locked.size());
        for (Account account : locked) {
            accountMap.put(account.getId(), account);
        }

        for (Long requiredId : sortedAccountIds) {
            if (!accountMap.containsKey(requiredId)) {
                throw new AccountNotFoundException(requiredId);
            }
        }
        return accountMap;
    }

    private void validateBalancedLegs(List<LedgerLeg> legs) {
        if (legs == null || legs.size() < 2) {
            throw new InvalidTransactionException(
                    "INSUFFICIENT_LEGS",
                    "Every double-entry journal transaction must contain at least 2 legs"
            );
        }
        long signedSum = 0L;
        for (LedgerLeg leg : legs) {
            if (leg.amountMinor() <= 0) {
                throw new InvalidTransactionException(
                        "INVALID_AMOUNT",
                        "All ledger legs must have strictly positive minor-unit amounts"
                );
            }
            signedSum = Math.addExact(signedSum, LedgerEntry.computeSignedAmount(leg.direction(), leg.amountMinor()));
        }
        if (signedSum != 0L) {
            throw new IllegalStateException(
                    "Zero-sum ledger invariant violated: SUM(signed_amount_minor)=" + signedSum
            );
        }
    }

    private void validateAccountsActiveAndCurrency(Map<Long, Account> lockedAccounts) {
        for (Account account : lockedAccounts.values()) {
            if (account.getStatus() != AccountStatus.ACTIVE) {
                throw new AccountFrozenException(account.getId(), account.getStatus());
            }
            if (!Account.DEFAULT_CURRENCY.equals(account.getCurrency())) {
                throw new InvalidTransactionException(
                        "CURRENCY_MISMATCH",
                        String.format("Account %d currency '%s' does not match required currency '%s'",
                                account.getId(), account.getCurrency(), Account.DEFAULT_CURRENCY)
                );
            }
        }
    }

    private List<Long> applyLegsToAccounts(List<LedgerLeg> legs, Map<Long, Account> lockedAccounts) {
        List<Long> balancesAfter = new ArrayList<>(legs.size());
        for (LedgerLeg leg : legs) {
            Account account = lockedAccounts.get(leg.accountId());
            long balanceAfter = account.applyEntry(leg.direction(), leg.amountMinor());
            balancesAfter.add(balanceAfter);
        }
        return balancesAfter;
    }

    private List<LedgerEntry> buildLedgerEntries(
            Long transactionId,
            List<LedgerLeg> legs,
            List<Long> balancesAfter
    ) {
        List<LedgerEntry> entries = new ArrayList<>(legs.size());
        for (int i = 0; i < legs.size(); i++) {
            LedgerLeg leg = legs.get(i);
            entries.add(new LedgerEntry(
                    transactionId,
                    leg.accountId(),
                    leg.direction(),
                    leg.amountMinor(),
                    balancesAfter.get(i)
            ));
        }
        return entries;
    }

    private String resolveReferenceId(String referenceId) {
        if (referenceId == null || referenceId.isBlank()) {
            return UUID.randomUUID().toString();
        }
        try {
            return UUID.fromString(referenceId.trim()).toString();
        } catch (IllegalArgumentException ex) {
            throw new InvalidTransactionException(
                    "INVALID_REFERENCE_ID",
                    "referenceId must be a valid UUID: " + referenceId
            );
        }
    }

    private RuntimeException translateConstraintViolation(
            DataIntegrityViolationException ex,
            String referenceId,
            Long reversalOfId
    ) {
        String details = collectCauseMessages(ex);
        if (reversalOfId != null
                && (details.contains("uk_journal_txn_reversal_of") || details.contains("reversal_of_id"))) {
            return new AlreadyReversedException(reversalOfId, ex);
        }
        if (details.contains("uk_journal_txn_reference") || details.contains("reference_id")) {
            return new InvalidTransactionException(
                    "DUPLICATE_REFERENCE_ID",
                    "A journal transaction with referenceId '" + referenceId + "' already exists"
            );
        }
        return ex;
    }

    private String collectCauseMessages(Throwable throwable) {
        StringBuilder sb = new StringBuilder();
        Throwable cur = throwable;
        int depth = 0;
        while (cur != null && depth < 12) {
            if (cur.getMessage() != null) {
                sb.append(cur.getMessage()).append(' ');
            }
            cur = cur.getCause();
            depth++;
        }
        return sb.toString();
    }
}
