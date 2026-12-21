package com.mfs.wallet.api.dto;

import java.time.Instant;
import java.util.Map;

public record ApiErrorResponse(
        String errorCode,
        String message,
        int status,
        String path,
        Instant timestamp,
        Map<String, String> fieldErrors
) {
    public static ApiErrorResponse of(String errorCode, String message, int status, String path) {
        return new ApiErrorResponse(errorCode, message, status, path, Instant.now(), Map.of());
    }

    public static ApiErrorResponse withFieldErrors(
            String errorCode,
            String message,
            int status,
            String path,
            Map<String, String> fieldErrors
    ) {
        return new ApiErrorResponse(errorCode, message, status, path, Instant.now(), fieldErrors);
    }
}
