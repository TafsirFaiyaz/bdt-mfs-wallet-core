package com.mfs.wallet.service;

import com.mfs.wallet.domain.entity.Account;
import com.mfs.wallet.domain.entity.AccountRiskProfile;
import com.mfs.wallet.domain.entity.JournalTransaction;
import com.mfs.wallet.domain.entity.LedgerEntry;
import com.mfs.wallet.domain.enums.AccountStatus;
import com.mfs.wallet.domain.enums.AccountType;
import com.mfs.wallet.exception.AccountNotFoundException;
import com.mfs.wallet.exception.InvalidTransactionException;
import com.mfs.wallet.exception.TransactionNotFoundException;
import com.mfs.wallet.repository.AccountRepository;
import com.mfs.wallet.repository.AccountRiskProfileRepository;
import com.mfs.wallet.repository.JournalTransactionRepository;
import com.mfs.wallet.repository.LedgerEntryRepository;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.util.List;

@Service
public class AccountService {

    private final AccountRepository accountRepository;
    private final AccountRiskProfileRepository accountRiskProfileRepository;
    private final JournalTransactionRepository journalTransactionRepository;
    private final LedgerEntryRepository ledgerEntryRepository;

    public AccountService(
            AccountRepository accountRepository,
            AccountRiskProfileRepository accountRiskProfileRepository,
            JournalTransactionRepository journalTransactionRepository,
            LedgerEntryRepository ledgerEntryRepository
    ) {
        this.accountRepository = accountRepository;
        this.accountRiskProfileRepository = accountRiskProfileRepository;
        this.journalTransactionRepository = journalTransactionRepository;
        this.ledgerEntryRepository = ledgerEntryRepository;
    }

    @Transactional
    public Account createAccount(String accountCode, AccountType accountType) {
        boolean allowNegative = (accountType == AccountType.SYSTEM_FLOAT);
        Account account = new Account(accountCode.trim(), accountType, Account.DEFAULT_CURRENCY, allowNegative);
        try {
            Account saved = accountRepository.saveAndFlush(account);
            if (accountType == AccountType.USER_WALLET || accountType == AccountType.MERCHANT_WALLET) {
                accountRiskProfileRepository.saveAndFlush(new AccountRiskProfile(saved.getId()));
            }
            return saved;
        } catch (DataIntegrityViolationException ex) {
            throw new InvalidTransactionException(
                    "DUPLICATE_ACCOUNT_CODE",
                    "Account with code '" + accountCode + "' already exists"
            );
        }
    }

    @Transactional(readOnly = true)
    public Account getAccount(Long accountId) {
        return accountRepository.findById(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
    }

    @Transactional
    public Account updateStatus(Long accountId, AccountStatus status) {
        Account account = accountRepository.findById(accountId)
                .orElseThrow(() -> new AccountNotFoundException(accountId));
        account.setStatus(status);
        return accountRepository.save(account);
    }

    @Transactional(readOnly = true)
    public List<LedgerEntry> getAccountLedger(Long accountId) {
        if (!accountRepository.existsById(accountId)) {
            throw new AccountNotFoundException(accountId);
        }
        return ledgerEntryRepository.findByAccountIdOrderByIdDesc(accountId);
    }

    @Transactional(readOnly = true)
    public PostedTransactionResult getTransaction(Long transactionId) {
        JournalTransaction txn = journalTransactionRepository.findById(transactionId)
                .orElseThrow(() -> new TransactionNotFoundException(transactionId));
        List<LedgerEntry> entries = ledgerEntryRepository.findByTransactionIdOrderByIdAsc(transactionId);
        return new PostedTransactionResult(txn, entries);
    }
}
