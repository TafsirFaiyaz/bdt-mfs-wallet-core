package com.mfs.wallet.repository;

import com.mfs.wallet.domain.entity.FraudAuditEvent;
import com.mfs.wallet.domain.enums.FraudDecision;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.Repository;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.List;

/**
 * Append-only repository for immutable {@link FraudAuditEvent} records.
 */
public interface FraudAuditEventRepository extends Repository<FraudAuditEvent, Long> {

    FraudAuditEvent save(FraudAuditEvent entity);

    List<FraudAuditEvent> findByAccountIdOrderByIdDesc(Long accountId);

    long countByAccountIdAndDecision(Long accountId, FraudDecision decision);

    @Query("""
            SELECT e
            FROM FraudAuditEvent e
            WHERE (:accountId IS NULL OR e.accountId = :accountId)
              AND (:decision IS NULL OR e.decision = :decision)
              AND (:from IS NULL OR e.createdAt >= :from)
              AND (:to IS NULL OR e.createdAt <= :to)
            ORDER BY e.createdAt DESC, e.id DESC
            """)
    Page<FraudAuditEvent> searchEvents(
            @Param("accountId") Long accountId,
            @Param("decision") FraudDecision decision,
            @Param("from") Instant from,
            @Param("to") Instant to,
            Pageable pageable
    );
}
