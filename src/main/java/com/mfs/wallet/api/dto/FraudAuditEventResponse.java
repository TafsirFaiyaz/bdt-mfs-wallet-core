package com.mfs.wallet.api.dto;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.mfs.wallet.domain.entity.FraudAuditEvent;
import com.mfs.wallet.domain.enums.FraudDecision;

import java.time.Instant;

public record FraudAuditEventResponse(
        Long id,
        String transactionRefId,
        Long accountId,
        Long counterpartyId,
        long amountMinor,
        FraudDecision decision,
        int totalRiskScore,
        JsonNode triggeredRules,
        JsonNode accountTrustSnapshot,
        Instant createdAt
) {
    public static FraudAuditEventResponse from(FraudAuditEvent event, ObjectMapper objectMapper) {
        return new FraudAuditEventResponse(
                event.getId(),
                event.getTransactionRefId(),
                event.getAccountId(),
                event.getCounterpartyId(),
                event.getAmountMinor(),
                event.getDecision(),
                event.getTotalRiskScore(),
                parseJson(objectMapper, event.getTriggeredRules()),
                parseJson(objectMapper, event.getAccountTrustSnapshot()),
                event.getCreatedAt()
        );
    }

    private static JsonNode parseJson(ObjectMapper mapper, String raw) {
        try {
            return mapper.readTree(raw);
        } catch (Exception ex) {
            return mapper.nullNode();
        }
    }
}
