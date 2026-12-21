package com.mfs.wallet.domain.entity;

import com.mfs.wallet.domain.enums.AccountStatus;
import com.mfs.wallet.domain.enums.AccountType;
import com.mfs.wallet.domain.enums.EntryDirection;
import com.mfs.wallet.exception.InsufficientFundsException;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;
import jakarta.persistence.Version;

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "accounts")
public class Account {

    public static final String DEFAULT_CURRENCY = "BDT";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "account_code", nullable = false, unique = true, length = 64)
    private String accountCode;

    @Enumerated(EnumType.STRING)
    @Column(name = "account_type", nullable = false, length = 32, columnDefinition = "VARCHAR(32)")
    private AccountType accountType;

    @Column(name = "currency", nullable = false, length = 3, columnDefinition = "CHAR(3)")
    private String currency = DEFAULT_CURRENCY;

    @Column(name = "balance_minor", nullable = false)
    private long balanceMinor;

    @Version
    @Column(name = "version", nullable = false)
    private long version;

    @Column(name = "allow_negative", nullable = false, columnDefinition = "BOOLEAN")
    private boolean allowNegative;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private AccountStatus status = AccountStatus.ACTIVE;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant updatedAt;

    protected Account() {
        // Required by JPA
    }

    public Account(String accountCode, AccountType accountType, String currency, boolean allowNegative) {
        this.accountCode = Objects.requireNonNull(accountCode, "accountCode must not be null");
        this.accountType = Objects.requireNonNull(accountType, "accountType must not be null");
        this.currency = currency != null ? currency : DEFAULT_CURRENCY;
        this.balanceMinor = 0L;
        this.allowNegative = allowNegative;
        this.status = AccountStatus.ACTIVE;
    }

    @PrePersist
    void onCreate() {
        Instant now = Instant.now();
        if (this.createdAt == null) {
            this.createdAt = now;
        }
        this.updatedAt = now;
    }

    @PreUpdate
    void onUpdate() {
        this.updatedAt = Instant.now();
    }

    /**
     * Applies a ledger leg to this account's running balance using exact 64-bit integer arithmetic.
     *
     * Credit-normal wallet convention:
     *   - DEBIT  decreases balanceMinor by amountMinor
     *   - CREDIT increases balanceMinor by amountMinor
     *
     * @return the resulting balance_after_minor
     */
    public long applyEntry(EntryDirection direction, long amountMinor) {
        if (amountMinor <= 0) {
            throw new IllegalArgumentException("Ledger entry amountMinor must be strictly positive");
        }
        if (direction == EntryDirection.DEBIT) {
            if (!this.allowNegative && this.balanceMinor < amountMinor) {
                throw new InsufficientFundsException(this.id, this.balanceMinor, amountMinor);
            }
            this.balanceMinor = Math.subtractExact(this.balanceMinor, amountMinor);
        } else {
            this.balanceMinor = Math.addExact(this.balanceMinor, amountMinor);
        }
        return this.balanceMinor;
    }

    public Long getId() {
        return id;
    }

    public String getAccountCode() {
        return accountCode;
    }

    public AccountType getAccountType() {
        return accountType;
    }

    public String getCurrency() {
        return currency;
    }

    public long getBalanceMinor() {
        return balanceMinor;
    }

    public long getVersion() {
        return version;
    }

    public boolean isAllowNegative() {
        return allowNegative;
    }

    public AccountStatus getStatus() {
        return status;
    }

    public void setStatus(AccountStatus status) {
        this.status = Objects.requireNonNull(status, "status must not be null");
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
