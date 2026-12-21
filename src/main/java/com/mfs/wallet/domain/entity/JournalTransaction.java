package com.mfs.wallet.domain.entity;

import com.mfs.wallet.domain.enums.TransactionStatus;
import com.mfs.wallet.domain.enums.TransactionType;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Objects;

@Entity
@Table(name = "journal_transactions")
public class JournalTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "reference_id", nullable = false, unique = true, length = 36, columnDefinition = "CHAR(36)")
    private String referenceId;

    @Enumerated(EnumType.STRING)
    @Column(name = "txn_type", nullable = false, length = 32, columnDefinition = "VARCHAR(32)")
    private TransactionType txnType;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, length = 20, columnDefinition = "VARCHAR(20)")
    private TransactionStatus status;

    @Column(name = "reversal_of_id", unique = true)
    private Long reversalOfId;

    @Column(name = "description", length = 255)
    private String description;

    @Column(name = "value_date", nullable = false)
    private LocalDate valueDate;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant createdAt;

    protected JournalTransaction() {
        // Required by JPA
    }

    public JournalTransaction(
            String referenceId,
            TransactionType txnType,
            TransactionStatus status,
            Long reversalOfId,
            String description,
            LocalDate valueDate
    ) {
        this.referenceId = Objects.requireNonNull(referenceId, "referenceId must not be null");
        this.txnType = Objects.requireNonNull(txnType, "txnType must not be null");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.reversalOfId = reversalOfId;
        this.description = description;
        this.valueDate = Objects.requireNonNull(valueDate, "valueDate must not be null");
    }

    @PrePersist
    void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public void markReversed() {
        this.status = TransactionStatus.REVERSED;
    }

    public Long getId() {
        return id;
    }

    public String getReferenceId() {
        return referenceId;
    }

    public TransactionType getTxnType() {
        return txnType;
    }

    public TransactionStatus getStatus() {
        return status;
    }

    public Long getReversalOfId() {
        return reversalOfId;
    }

    public String getDescription() {
        return description;
    }

    public LocalDate getValueDate() {
        return valueDate;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
