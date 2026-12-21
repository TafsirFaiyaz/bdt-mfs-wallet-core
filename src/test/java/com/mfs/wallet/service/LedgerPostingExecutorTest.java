package com.mfs.wallet.service;

import com.mfs.wallet.domain.entity.Account;
import com.mfs.wallet.domain.entity.JournalTransaction;
import com.mfs.wallet.domain.entity.LedgerEntry;
import com.mfs.wallet.domain.enums.AccountStatus;
import com.mfs.wallet.domain.enums.AccountType;
import com.mfs.wallet.domain.enums.EntryDirection;
import com.mfs.wallet.domain.enums.TransactionStatus;
import com.mfs.wallet.domain.enums.TransactionType;
import com.mfs.wallet.exception.AccountFrozenException;
import com.mfs.wallet.exception.AlreadyReversedException;
import com.mfs.wallet.exception.InsufficientFundsException;
import com.mfs.wallet.repository.AccountRepository;
import com.mfs.wallet.repository.JournalTransactionRepository;
import com.mfs.wallet.repository.LedgerEntryRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyCollection;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class LedgerPostingExecutorTest {

    @Mock
    private AccountRepository accountRepository;
    @Mock
    private JournalTransactionRepository journalTransactionRepository;
    @Mock
    private LedgerEntryRepository ledgerEntryRepository;

    private LedgerPostingExecutor executor;

    @BeforeEach
    void setUp() {
        executor = new LedgerPostingExecutor(accountRepository, journalTransactionRepository, ledgerEntryRepository);
    }

    @Test
    @SuppressWarnings("unchecked")
    void locksAccountsInStrictlyAscendingIdOrderRegardlessOfDirection() {
        Account wallet10 = createAccount(10L, "W-10", AccountType.USER_WALLET, 50_000L, false);
        Account wallet42 = createAccount(42L, "W-42", AccountType.USER_WALLET, 100_000L, false);

        when(accountRepository.findAllByIdInOrderByIdAscForUpdate(anyCollection()))
                .thenReturn(List.of(wallet10, wallet42));
        when(journalTransactionRepository.saveAndFlush(any(JournalTransaction.class)))
                .thenAnswer(inv -> {
                    JournalTransaction txn = inv.getArgument(0);
                    ReflectionTestUtils.setField(txn, "id", 99L);
                    return txn;
                });
        when(ledgerEntryRepository.saveAll(anyList())).thenAnswer(inv -> inv.getArgument(0));

        // Transfer from higher ID (42) to lower ID (10)
        List<LedgerLeg> legs = List.of(
                new LedgerLeg(42L, EntryDirection.DEBIT, 10_000L),
                new LedgerLeg(10L, EntryDirection.CREDIT, 10_000L)
        );

        PostedTransactionResult result = executor.postBalancedTransaction(
                TransactionType.P2P_TRANSFER, null, "B -> A", legs, null
        );

        ArgumentCaptor<Collection<Long>> lockIdsCaptor = ArgumentCaptor.forClass(Collection.class);
        verify(accountRepository).findAllByIdInOrderByIdAscForUpdate(lockIdsCaptor.capture());
        assertThat(lockIdsCaptor.getValue()).containsExactly(10L, 42L);

        assertThat(wallet42.getBalanceMinor()).isEqualTo(90_000L);
        assertThat(wallet10.getBalanceMinor()).isEqualTo(60_000L);
        assertThat(result.entries()).hasSize(2);
        long signedSum = result.entries().stream().mapToLong(LedgerEntry::getSignedAmountMinor).sum();
        assertThat(signedSum).isZero();
    }

    @Test
    void overdraftThrowsInsufficientFundsWithoutWritingJournalOrLedgerRows() {
        Account sender = createAccount(1L, "W-1", AccountType.USER_WALLET, 5_000L, false);
        Account receiver = createAccount(2L, "W-2", AccountType.USER_WALLET, 0L, false);

        when(accountRepository.findAllByIdInOrderByIdAscForUpdate(anyCollection()))
                .thenReturn(List.of(sender, receiver));

        List<LedgerLeg> legs = List.of(
                new LedgerLeg(1L, EntryDirection.DEBIT, 10_000L),
                new LedgerLeg(2L, EntryDirection.CREDIT, 10_000L)
        );

        assertThatThrownBy(() -> executor.postBalancedTransaction(
                TransactionType.P2P_TRANSFER, null, "Overdraft attempt", legs, null
        )).isInstanceOf(InsufficientFundsException.class);

        verify(journalTransactionRepository, never()).saveAndFlush(any());
        verify(ledgerEntryRepository, never()).saveAll(any());
    }

    @Test
    void rejectsFrozenAccount() {
        Account sender = createAccount(1L, "W-1", AccountType.USER_WALLET, 50_000L, false);
        sender.setStatus(AccountStatus.FROZEN);
        Account receiver = createAccount(2L, "W-2", AccountType.USER_WALLET, 0L, false);

        when(accountRepository.findAllByIdInOrderByIdAscForUpdate(anyCollection()))
                .thenReturn(List.of(sender, receiver));

        List<LedgerLeg> legs = List.of(
                new LedgerLeg(1L, EntryDirection.DEBIT, 10_000L),
                new LedgerLeg(2L, EntryDirection.CREDIT, 10_000L)
        );

        assertThatThrownBy(() -> executor.postBalancedTransaction(
                TransactionType.P2P_TRANSFER, null, "Frozen test", legs, null
        )).isInstanceOf(AccountFrozenException.class);
    }

    @Test
    void rejectsUnbalancedLegsBeforeLockingDatabase() {
        List<LedgerLeg> unbalanced = List.of(
                new LedgerLeg(1L, EntryDirection.DEBIT, 10_000L),
                new LedgerLeg(2L, EntryDirection.CREDIT, 9_500L)
        );

        assertThatThrownBy(() -> executor.postBalancedTransaction(
                TransactionType.P2P_TRANSFER, null, "Bad legs", unbalanced, null
        )).isInstanceOf(IllegalStateException.class);

        verify(accountRepository, never()).findAllByIdInOrderByIdAscForUpdate(anyCollection());
    }

    @Test
    void translatesDuplicateReversalUniqueConstraintIntoAlreadyReversedException() {
        Account sender = createAccount(1L, "W-1", AccountType.USER_WALLET, 90_000L, false);
        Account receiver = createAccount(2L, "W-2", AccountType.USER_WALLET, 10_000L, false);

        LedgerEntry origDebit = new LedgerEntry(55L, 1L, EntryDirection.DEBIT, 10_000L, 90_000L);
        LedgerEntry origCredit = new LedgerEntry(55L, 2L, EntryDirection.CREDIT, 10_000L, 10_000L);
        JournalTransaction original = new JournalTransaction(
                UUID.randomUUID().toString(),
                TransactionType.P2P_TRANSFER,
                TransactionStatus.POSTED,
                null,
                "Original",
                LocalDate.now()
        );
        ReflectionTestUtils.setField(original, "id", 55L);

        when(ledgerEntryRepository.findByTransactionIdOrderByIdAsc(55L)).thenReturn(List.of(origDebit, origCredit));
        when(accountRepository.findAllByIdInOrderByIdAscForUpdate(anyCollection())).thenReturn(List.of(sender, receiver));
        when(journalTransactionRepository.findByIdForUpdate(55L)).thenReturn(Optional.of(original));
        when(journalTransactionRepository.existsByReversalOfId(55L)).thenReturn(false);
        when(journalTransactionRepository.saveAndFlush(any(JournalTransaction.class)))
                .thenThrow(new DataIntegrityViolationException(
                        "Duplicate entry '55' for key 'journal_transactions.uk_journal_txn_reversal_of'"
                ));

        assertThatThrownBy(() -> executor.executeReversal(55L, "Duplicate reversal"))
                .isInstanceOf(AlreadyReversedException.class);
    }

    private Account createAccount(Long id, String code, AccountType type, long balanceMinor, boolean allowNegative) {
        Account account = new Account(code, type, Account.DEFAULT_CURRENCY, allowNegative);
        ReflectionTestUtils.setField(account, "id", id);
        ReflectionTestUtils.setField(account, "balanceMinor", balanceMinor);
        return account;
    }
}
