package com.mfs.wallet.service;

import com.mfs.wallet.config.LedgerProperties;
import com.mfs.wallet.domain.entity.Account;
import com.mfs.wallet.domain.enums.AccountType;
import com.mfs.wallet.domain.enums.EntryDirection;
import com.mfs.wallet.domain.enums.TransactionType;
import com.mfs.wallet.exception.AccountNotFoundException;
import com.mfs.wallet.exception.InvalidTransactionException;
import com.mfs.wallet.exception.SelfTransferException;
import com.mfs.wallet.fraud.FraudEvaluationService;
import com.mfs.wallet.repository.AccountRepository;
import org.springframework.stereotype.Service;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Core MFS double-entry ledger service supporting:
 * <ul>
 *   <li>{@code P2P_TRANSFER}: debits sender wallet, credits receiver wallet</li>
 *   <li>{@code CASH_IN}: debits {@code SYSTEM_CASH_IN_FLOAT}, credits target wallet</li>
 *   <li>{@code MERCHANT_PAYMENT}: debits user wallet, splits credits across merchant wallet and optional {@code FEE_REVENUE}</li>
 *   <li>{@code REVERSAL}: appends opposite legs linked via unique {@code reversal_of_id}</li>
 * </ul>
 *
 * <p>Every entry point runs inside {@link DeadlockRetryExecutor} outside the transactional
 * boundary managed by {@link LedgerPostingExecutor}.
 */
@Service
public class LedgerTransferService {

    private final LedgerPostingExecutor postingExecutor;
    private final DeadlockRetryExecutor retryExecutor;
    private final AccountRepository accountRepository;
    private final LedgerProperties ledgerProperties;
    private final FraudEvaluationService fraudEvaluationService;

    public LedgerTransferService(
            LedgerPostingExecutor postingExecutor,
            DeadlockRetryExecutor retryExecutor,
            AccountRepository accountRepository,
            LedgerProperties ledgerProperties,
            FraudEvaluationService fraudEvaluationService
    ) {
        this.postingExecutor = postingExecutor;
        this.retryExecutor = retryExecutor;
        this.accountRepository = accountRepository;
        this.ledgerProperties = ledgerProperties;
        this.fraudEvaluationService = fraudEvaluationService;
    }

    /**
     * Atomically transfers {@code amountMinor} paisa from {@code fromAccountId} to {@code toAccountId}.
     */
    public PostedTransactionResult executeTransfer(
            Long fromAccountId,
            Long toAccountId,
            long amountMinor,
            String referenceId,
            String description
    ) {
        Objects.requireNonNull(fromAccountId, "fromAccountId must not be null");
        Objects.requireNonNull(toAccountId, "toAccountId must not be null");
        if (fromAccountId.equals(toAccountId)) {
            throw new SelfTransferException(fromAccountId);
        }
        validatePositiveAmount(amountMinor, "amountMinor");

        // Ensure risk profile exists BEFORE accounts are locked FOR UPDATE (avoids InnoDB FK S-lock deadlock).
        fraudEvaluationService.ensureProfileInitialized(fromAccountId);

        List<LedgerLeg> legs = List.of(
                new LedgerLeg(fromAccountId, EntryDirection.DEBIT, amountMinor),
                new LedgerLeg(toAccountId, EntryDirection.CREDIT, amountMinor)
        );

        return retryExecutor.executeWithRetry("P2P_TRANSFER", () ->
                postingExecutor.postBalancedTransaction(
                        TransactionType.P2P_TRANSFER,
                        referenceId,
                        description,
                        legs,
                        lockedAccounts -> {
                            Account sender = lockedAccounts.get(fromAccountId);
                            Account receiver = lockedAccounts.get(toAccountId);
                            ensureWalletAccount(sender, "Sender");
                            ensureWalletAccount(receiver, "Receiver");
                        },
                        resolvedRefId -> fraudEvaluationService.evaluateOutgoingTransfer(
                                fromAccountId,
                                toAccountId,
                                amountMinor,
                                TransactionType.P2P_TRANSFER,
                                resolvedRefId
                        )
                )
        );
    }

    /**
     * Funds a user or merchant wallet by debiting {@code SYSTEM_CASH_IN_FLOAT} and crediting {@code targetAccountId}.
     */
    public PostedTransactionResult executeCashIn(
            Long targetAccountId,
            long amountMinor,
            String referenceId,
            String description
    ) {
        Objects.requireNonNull(targetAccountId, "targetAccountId must not be null");
        validatePositiveAmount(amountMinor, "amountMinor");

        String floatCode = ledgerProperties.getSystemAccounts().getCashInFloatCode();
        Long floatAccountId = accountRepository.findIdByAccountCode(floatCode)
                .orElseThrow(() -> new AccountNotFoundException(floatCode));

        if (floatAccountId.equals(targetAccountId)) {
            throw new SelfTransferException(targetAccountId);
        }

        List<LedgerLeg> legs = List.of(
                new LedgerLeg(floatAccountId, EntryDirection.DEBIT, amountMinor),
                new LedgerLeg(targetAccountId, EntryDirection.CREDIT, amountMinor)
        );

        return retryExecutor.executeWithRetry("CASH_IN", () ->
                postingExecutor.postBalancedTransaction(
                        TransactionType.CASH_IN,
                        referenceId,
                        description,
                        legs,
                        lockedAccounts -> {
                            Account floatAccount = lockedAccounts.get(floatAccountId);
                            Account targetAccount = lockedAccounts.get(targetAccountId);
                            if (floatAccount.getAccountType() != AccountType.SYSTEM_FLOAT) {
                                throw new InvalidTransactionException(
                                        "INVALID_SYSTEM_FLOAT_ACCOUNT",
                                        "Configured cash-in float account must have type SYSTEM_FLOAT"
                                );
                            }
                            ensureWalletAccount(targetAccount, "Cash-in target");
                        }
                )
        );
    }

    /**
     * Executes a merchant payment: debits {@code payerAccountId} for {@code amountMinor},
     * credits {@code merchantAccountId} for {@code amountMinor - feeMinor}, and (when {@code feeMinor > 0})
     * credits {@code FEE_REVENUE} for {@code feeMinor}.
     */
    public PostedTransactionResult executeMerchantPayment(
            Long payerAccountId,
            Long merchantAccountId,
            long amountMinor,
            long feeMinor,
            String referenceId,
            String description
    ) {
        Objects.requireNonNull(payerAccountId, "payerAccountId must not be null");
        Objects.requireNonNull(merchantAccountId, "merchantAccountId must not be null");
        if (payerAccountId.equals(merchantAccountId)) {
            throw new SelfTransferException(payerAccountId);
        }
        validatePositiveAmount(amountMinor, "amountMinor");
        if (feeMinor < 0) {
            throw new InvalidTransactionException("INVALID_FEE", "feeMinor cannot be negative");
        }
        if (feeMinor >= amountMinor) {
            throw new InvalidTransactionException(
                    "INVALID_FEE",
                    "feeMinor must be strictly less than amountMinor so merchant receives a positive net amount"
            );
        }

        long netMerchantMinor = Math.subtractExact(amountMinor, feeMinor);
        List<LedgerLeg> legs = new ArrayList<>(feeMinor > 0 ? 3 : 2);
        legs.add(new LedgerLeg(payerAccountId, EntryDirection.DEBIT, amountMinor));
        legs.add(new LedgerLeg(merchantAccountId, EntryDirection.CREDIT, netMerchantMinor));

        Long feeAccountId = null;
        if (feeMinor > 0) {
            String feeCode = ledgerProperties.getSystemAccounts().getFeeRevenueCode();
            feeAccountId = accountRepository.findIdByAccountCode(feeCode)
                    .orElseThrow(() -> new AccountNotFoundException(feeCode));
            if (feeAccountId.equals(payerAccountId) || feeAccountId.equals(merchantAccountId)) {
                throw new InvalidTransactionException(
                        "INVALID_FEE_ACCOUNT",
                        "Fee revenue account cannot be the payer or merchant account"
                );
            }
            legs.add(new LedgerLeg(feeAccountId, EntryDirection.CREDIT, feeMinor));
        }

        final Long resolvedFeeAccountId = feeAccountId;
        fraudEvaluationService.ensureProfileInitialized(payerAccountId);

        return retryExecutor.executeWithRetry("MERCHANT_PAYMENT", () ->
                postingExecutor.postBalancedTransaction(
                        TransactionType.MERCHANT_PAYMENT,
                        referenceId,
                        description,
                        legs,
                        lockedAccounts -> {
                            Account payer = lockedAccounts.get(payerAccountId);
                            Account merchant = lockedAccounts.get(merchantAccountId);
                            if (payer.getAccountType() != AccountType.USER_WALLET) {
                                throw new InvalidTransactionException(
                                        "INVALID_PAYER_ACCOUNT_TYPE",
                                        "Merchant payment payer must be a USER_WALLET"
                                );
                            }
                            if (merchant.getAccountType() != AccountType.MERCHANT_WALLET) {
                                throw new InvalidTransactionException(
                                        "INVALID_MERCHANT_ACCOUNT_TYPE",
                                        "Merchant payment recipient must be a MERCHANT_WALLET"
                                );
                            }
                            if (resolvedFeeAccountId != null) {
                                Account feeAccount = lockedAccounts.get(resolvedFeeAccountId);
                                if (feeAccount.getAccountType() != AccountType.FEE_REVENUE) {
                                    throw new InvalidTransactionException(
                                            "INVALID_FEE_ACCOUNT_TYPE",
                                            "Configured fee account must have type FEE_REVENUE"
                                    );
                                }
                            }
                        },
                        resolvedRefId -> fraudEvaluationService.evaluateOutgoingTransfer(
                                payerAccountId,
                                merchantAccountId,
                                amountMinor,
                                TransactionType.MERCHANT_PAYMENT,
                                resolvedRefId
                        )
                )
        );
    }

    /**
     * Reverses an existing {@code POSTED} journal transaction by creating a new {@code REVERSAL}
     * transaction with opposite legs linked via {@code reversal_of_id}.
     */
    public PostedTransactionResult reverseTransaction(Long transactionId, String reason) {
        Objects.requireNonNull(transactionId, "transactionId must not be null");
        return retryExecutor.executeWithRetry("REVERSAL", () ->
                postingExecutor.executeReversal(transactionId, reason)
        );
    }

    private void validatePositiveAmount(long amountMinor, String fieldName) {
        if (amountMinor <= 0) {
            throw new InvalidTransactionException(
                    "INVALID_AMOUNT",
                    fieldName + " must be strictly positive (in paisa)"
            );
        }
    }

    private void ensureWalletAccount(Account account, String role) {
        if (account.getAccountType() != AccountType.USER_WALLET
                && account.getAccountType() != AccountType.MERCHANT_WALLET) {
            throw new InvalidTransactionException(
                    "INVALID_ACCOUNT_TYPE",
                    String.format("%s account %d must be a USER_WALLET or MERCHANT_WALLET (found %s)",
                            role, account.getId(), account.getAccountType())
            );
        }
    }
}
