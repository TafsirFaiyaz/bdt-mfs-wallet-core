package com.mfs.wallet.idempotency;

import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;

public record IdempotentExecutionResult(
        int statusCode,
        String responseBodyJson,
        boolean replayed
) {
    public ResponseEntity<String> toResponseEntity() {
        ResponseEntity.BodyBuilder builder = ResponseEntity.status(statusCode)
                .contentType(MediaType.APPLICATION_JSON);
        if (replayed) {
            builder.header(IdempotencyHeaders.IDEMPOTENCY_REPLAYED, "true");
        }
        return builder.body(responseBodyJson);
    }

    public HttpHeaders buildHeaders() {
        HttpHeaders headers = new HttpHeaders();
        headers.setContentType(MediaType.APPLICATION_JSON);
        if (replayed) {
            headers.add(IdempotencyHeaders.IDEMPOTENCY_REPLAYED, "true");
        }
        return headers;
    }
}
