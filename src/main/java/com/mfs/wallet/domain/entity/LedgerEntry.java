package com.mfs.wallet.domain.entity;

import com.mfs.wallet.domain.enums.EntryDirection;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import org.hibernate.annotations.Immutable;

import java.time.Instant;
import java.util.Objects;

/**
 * Append-only double-entry ledger line item.
 * Rows in {@code ledger_entries} are strictly immutable; corrections are recorded
 * via compensating {@code REVERSAL} transactions.
 */
@Entity
@Immutable
@Table(name = "ledger_entries")
public class LedgerEntry {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "transaction_id", nullable = false, updatable = false)
    private Long transactionId;

    @Column(name = "account_id", nullable = false, updatable = false)
    private Long accountId;

    @Enumerated(EnumType.STRING)
    @Column(name = "direction", nullable = false, updatable = false, length = 10, columnDefinition = "VARCHAR(10)")
    private EntryDirection direction;

    @Column(name = "amount_minor", nullable = false, updatable = false)
    private long amountMinor;

    /**
     * Computed and stored by MySQL 8: +amount_minor for DEBIT, -amount_minor for CREDIT.
     */
    @Column(name = "signed_amount_minor", insertable = false, updatable = false)
    private Long signedAmountMinor;

    @Column(name = "balance_after_minor", nullable = false, updatable = false)
    private long balanceAfterMinor;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant createdAt;

    protected LedgerEntry() {
        // Required by JPA
    }

    public LedgerEntry(
            Long transactionId,
            Long accountId,
            EntryDirection direction,
            long amountMinor,
            long balanceAfterMinor
    ) {
        this.transactionId = Objects.requireNonNull(transactionId, "transactionId must not be null");
        this.accountId = Objects.requireNonNull(accountId, "accountId must not be null");
        this.direction = Objects.requireNonNull(direction, "direction must not be null");
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("amountMinor must be strictly positive");
        }
        this.amountMinor = amountMinor;
        this.signedAmountMinor = computeSignedAmount(direction, amountMinor);
        this.balanceAfterMinor = balanceAfterMinor;
    }

    @PrePersist
    void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public static long computeSignedAmount(EntryDirection direction, long amountMinor) {
        return direction == EntryDirection.DEBIT ? amountMinor : Math.negateExact(amountMinor);
    }

    public Long getId() {
        return id;
    }

    public Long getTransactionId() {
        return transactionId;
    }

    public Long getAccountId() {
        return accountId;
    }

    public EntryDirection getDirection() {
        return direction;
    }

    public long getAmountMinor() {
        return amountMinor;
    }

    public long getSignedAmountMinor() {
        return signedAmountMinor != null
                ? signedAmountMinor
                : computeSignedAmount(direction, amountMinor);
    }

    public long getBalanceAfterMinor() {
        return balanceAfterMinor;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
