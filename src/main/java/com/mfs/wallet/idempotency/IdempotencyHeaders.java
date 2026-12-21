package com.mfs.wallet.idempotency;

import com.mfs.wallet.exception.InvalidIdempotencyKeyException;

import java.util.regex.Pattern;

public final class IdempotencyHeaders {

    public static final String IDEMPOTENCY_KEY = "Idempotency-Key";
    public static final String IDEMPOTENCY_REPLAYED = "Idempotency-Replayed";
    public static final int MAX_KEY_LENGTH = 128;

    private static final Pattern VALID_KEY_PATTERN = Pattern.compile("^[A-Za-z0-9._:-]{1,128}$");

    private IdempotencyHeaders() {
    }

    public static String validateAndNormalize(String rawKey) {
        if (rawKey == null || rawKey.isBlank()) {
            throw new InvalidIdempotencyKeyException(
                    "MISSING_IDEMPOTENCY_KEY",
                    "Header 'Idempotency-Key' is required for state-mutating wallet operations"
            );
        }
        String trimmed = rawKey.trim();
        if (trimmed.length() > MAX_KEY_LENGTH) {
            throw new InvalidIdempotencyKeyException(
                    "INVALID_IDEMPOTENCY_KEY",
                    "Header 'Idempotency-Key' must not exceed " + MAX_KEY_LENGTH + " characters"
            );
        }
        if (!VALID_KEY_PATTERN.matcher(trimmed).matches()) {
            throw new InvalidIdempotencyKeyException(
                    "INVALID_IDEMPOTENCY_KEY",
                    "Header 'Idempotency-Key' contains invalid characters (allowed: A-Z, a-z, 0-9, '.', '_', ':', '-')"
            );
        }
        return trimmed;
    }
}
