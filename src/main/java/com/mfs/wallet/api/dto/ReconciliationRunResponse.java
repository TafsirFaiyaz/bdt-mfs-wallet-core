package com.mfs.wallet.api.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.domain.entity.ReconciliationRun;
import com.mfs.wallet.domain.enums.ReconciliationStatus;

import java.time.Instant;
import java.time.LocalDate;

public record ReconciliationRunResponse(
        Long id,
        LocalDate runDate,
        Instant snapshotAt,
        ReconciliationStatus status,
        long totalDebitsMinor,
        long totalCreditsMinor,
        int unbalancedTxnCount,
        int driftedAccountCount,
        int negativeWalletCount,
        JsonNode discrepancyDetails,
        long durationMs,
        Instant createdAt
) {
    public static ReconciliationRunResponse from(ReconciliationRun run, ObjectMapper objectMapper) {
        JsonNode details;
        try {
            details = objectMapper.readTree(run.getDiscrepancyDetails());
        } catch (Exception ex) {
            details = objectMapper.nullNode();
        }
        return new ReconciliationRunResponse(
                run.getId(),
                run.getRunDate(),
                run.getSnapshotAt(),
                run.getStatus(),
                run.getTotalDebitsMinor(),
                run.getTotalCreditsMinor(),
                run.getUnbalancedTxnCount(),
                run.getDriftedAccountCount(),
                run.getNegativeWalletCount(),
                details,
                run.getDurationMs(),
                run.getCreatedAt()
        );
    }
}
