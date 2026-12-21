package com.mfs.wallet.idempotency;

import java.time.Instant;

public record IdempotencyClaimOutcome(
        Type type,
        Long claimId,
        Instant lockedUntil,
        Integer replayStatusCode,
        String replayBodyJson
) {
    public enum Type {
        CLAIMED,
        REPLAY,
        RETRY_CLAIM
    }

    public static IdempotencyClaimOutcome claimed(Long claimId, Instant lockedUntil) {
        return new IdempotencyClaimOutcome(Type.CLAIMED, claimId, lockedUntil, null, null);
    }

    public static IdempotencyClaimOutcome replay(int statusCode, String bodyJson) {
        return new IdempotencyClaimOutcome(Type.REPLAY, null, null, statusCode, bodyJson);
    }

    public static IdempotencyClaimOutcome retryClaim() {
        return new IdempotencyClaimOutcome(Type.RETRY_CLAIM, null, null, null, null);
    }
}
