package com.mfs.wallet.domain.entity;

import com.mfs.wallet.domain.enums.IdempotencyStatus;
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

import java.time.Instant;
import java.util.Objects;

@Entity
@Table(name = "idempotency_keys")
public class IdempotencyKey {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "actor_id", nullable = false, updatable = false)
    private Long actorId;

    @Column(name = "idempotency_key", nullable = false, updatable = false, length = 128)
    private String idempotencyKey;

    @Column(name = "request_hash", nullable = false, updatable = false, length = 64, columnDefinition = "CHAR(64)")
    private String requestHash;

    @Enumerated(EnumType.STRING)
    @Column(
            name = "status",
            nullable = false,
            columnDefinition = "ENUM('IN_PROGRESS', 'COMPLETED', 'FAILED_TERMINAL')"
    )
    private IdempotencyStatus status;

    @Column(name = "response_status_code")
    private Integer responseStatusCode;

    @Column(name = "response_body", columnDefinition = "JSON")
    private String responseBody;

    @Column(name = "transaction_id")
    private Long transactionId;

    @Column(name = "locked_until", nullable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant lockedUntil;

    @Column(name = "expires_at", nullable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant expiresAt;

    @Column(name = "created_at", nullable = false, updatable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false, columnDefinition = "TIMESTAMP(6)")
    private Instant updatedAt;

    protected IdempotencyKey() {
        // Required by JPA
    }

    public IdempotencyKey(
            Long actorId,
            String idempotencyKey,
            String requestHash,
            IdempotencyStatus status,
            Instant lockedUntil,
            Instant expiresAt
    ) {
        this.actorId = Objects.requireNonNull(actorId, "actorId must not be null");
        this.idempotencyKey = Objects.requireNonNull(idempotencyKey, "idempotencyKey must not be null");
        this.requestHash = Objects.requireNonNull(requestHash, "requestHash must not be null");
        this.status = Objects.requireNonNull(status, "status must not be null");
        this.lockedUntil = Objects.requireNonNull(lockedUntil, "lockedUntil must not be null");
        this.expiresAt = Objects.requireNonNull(expiresAt, "expiresAt must not be null");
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

    public void markCompleted(int statusCode, String responseBodyJson, Long transactionId) {
        this.status = IdempotencyStatus.COMPLETED;
        this.responseStatusCode = statusCode;
        this.responseBody = responseBodyJson;
        this.transactionId = transactionId;
    }

    public void markFailedTerminal(int statusCode, String responseBodyJson) {
        this.status = IdempotencyStatus.FAILED_TERMINAL;
        this.responseStatusCode = statusCode;
        this.responseBody = responseBodyJson;
    }

    public void reclaimLease(Instant newLockedUntil) {
        this.status = IdempotencyStatus.IN_PROGRESS;
        this.lockedUntil = Objects.requireNonNull(newLockedUntil, "newLockedUntil must not be null");
    }

    public Long getId() {
        return id;
    }

    public Long getActorId() {
        return actorId;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public String getRequestHash() {
        return requestHash;
    }

    public IdempotencyStatus getStatus() {
        return status;
    }

    public Integer getResponseStatusCode() {
        return responseStatusCode;
    }

    public String getResponseBody() {
        return responseBody;
    }

    public Long getTransactionId() {
        return transactionId;
    }

    public Instant getLockedUntil() {
        return lockedUntil;
    }

    public Instant getExpiresAt() {
        return expiresAt;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }
}
