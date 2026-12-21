package com.mfs.wallet.domain.entity;

import com.mfs.wallet.domain.enums.ReconciliationStatus;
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
@Table(name = "reconciliation_runs")
public class ReconciliationRun {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "run_date", nullable = false, updatable = false)
    private LocalDate runDate;

    @Column(name = "snapshot_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant snapshotAt;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false, updatable = false, length = 16, columnDefinition = "VARCHAR(16)")
    private ReconciliationStatus status;

    @Column(name = "total_debits_minor", nullable = false, updatable = false)
    private long totalDebitsMinor;

    @Column(name = "total_credits_minor", nullable = false, updatable = false)
    private long totalCreditsMinor;

    @Column(name = "unbalanced_txn_count", nullable = false, updatable = false)
    private int unbalancedTxnCount;

    @Column(name = "drifted_account_count", nullable = false, updatable = false)
    private int driftedAccountCount;

    @Column(name = "negative_wallet_count", nullable = false, updatable = false)
    private int negativeWalletCount;

    @Column(name = "discrepancy_details", nullable = false, updatable = false, columnDefinition = "JSON")
    private String discrepancyDetails;

    @Column(name = "duration_ms", nullable = false, updatable = false)
    private long durationMs;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant createdAt;

    protected ReconciliationRun() {
        // Required by JPA
    }

    public ReconciliationRun(
            LocalDate runDate,
            Instant snapshotAt,
            ReconciliationStatus status,
            long totalDebitsMinor,
            long totalCreditsMinor,
            int unbalancedTxnCount,
            int driftedAccountCount,
            int negativeWalletCount,
            String discrepancyDetails,
            long durationMs
    ) {
        this.runDate = Objects.requireNonNull(runDate, "runDate must not be null");
        this.snapshotAt = Objects.requireNonNull(snapshotAt, "snapshotAt must not be null");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.totalDebitsMinor = totalDebitsMinor;
        this.totalCreditsMinor = totalCreditsMinor;
        this.unbalancedTxnCount = unbalancedTxnCount;
        this.driftedAccountCount = driftedAccountCount;
        this.negativeWalletCount = negativeWalletCount;
        this.discrepancyDetails = Objects.requireNonNull(discrepancyDetails, "discrepancyDetails must not be null");
        this.durationMs = Math.max(0L, durationMs);
    }

    @PrePersist
    void onCreate() {
        if (this.createdAt == null) {
            this.createdAt = Instant.now();
        }
    }

    public Long getId() {
        return id;
    }

    public LocalDate getRunDate() {
        return runDate;
    }

    public Instant getSnapshotAt() {
        return snapshotAt;
    }

    public ReconciliationStatus getStatus() {
        return status;
    }

    public long getTotalDebitsMinor() {
        return totalDebitsMinor;
    }

    public long getTotalCreditsMinor() {
        return totalCreditsMinor;
    }

    public int getUnbalancedTxnCount() {
        return unbalancedTxnCount;
    }

    public int getDriftedAccountCount() {
        return driftedAccountCount;
    }

    public int getNegativeWalletCount() {
        return negativeWalletCount;
    }

    public String getDiscrepancyDetails() {
        return discrepancyDetails;
    }

    public long getDurationMs() {
        return durationMs;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }
}
