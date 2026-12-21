package com.mfs.wallet.idempotency;

import com.mfs.wallet.api.dto.TransferRequest;
import com.mfs.wallet.exception.InvalidIdempotencyKeyException;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;

import java.util.LinkedHashMap;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class RequestFingerprintServiceTest {

    private final RequestFingerprintService service = new RequestFingerprintService();

    @Test
    void producesIdenticalSha256RegardlessOfJsonKeyOrderingAndWhitespace() {
        String jsonA = """
                {
                  "fromAccountId": 10,
                  "toAccountId": 20,
                  "amountMinor": 10000,
                  "meta": { "b": 2, "a": 1 }
                }
                """;
        String jsonB = "{\"meta\":{\"a\":1,\"b\":2},\"amountMinor\":10000,\"toAccountId\":20,\"fromAccountId\":10}";

        String hashA = service.fingerprintRawJson("POST", "/api/v1/transfers", jsonA);
        String hashB = service.fingerprintRawJson("post", "/api/v1/transfers/", jsonB);

        assertThat(hashA).hasSize(64).matches("^[0-9a-f]{64}$");
        assertThat(hashA).isEqualTo(hashB);
    }

    @Test
    void producesIdenticalHashForMapsWithDifferentInsertionOrder() {
        Map<String, Object> m1 = new LinkedHashMap<>();
        m1.put("fromAccountId", 1L);
        m1.put("toAccountId", 2L);
        m1.put("amountMinor", 5000L);

        Map<String, Object> m2 = new LinkedHashMap<>();
        m2.put("amountMinor", 5000L);
        m2.put("toAccountId", 2L);
        m2.put("fromAccountId", 1L);

        assertThat(service.fingerprint("POST", "/api/v1/transfers", m1))
                .isEqualTo(service.fingerprint("POST", "/api/v1/transfers", m2));
    }

    @Test
    void producesDifferentHashWhenAmountOrPathChanges() {
        TransferRequest req1 = new TransferRequest(1L, 2L, 10_000L, null, "rent");
        TransferRequest req2 = new TransferRequest(1L, 2L, 20_000L, null, "rent");

        String h1 = service.fingerprint("POST", "/api/v1/transfers", req1);
        String h2 = service.fingerprint("POST", "/api/v1/transfers", req2);
        String h3 = service.fingerprint("POST", "/api/v1/cash-in", req1);

        assertThat(h1).isNotEqualTo(h2);
        assertThat(h1).isNotEqualTo(h3);
    }

    @Test
    void validatesIdempotencyKeyHeaderFormatAndLength() {
        assertThat(IdempotencyHeaders.validateAndNormalize("  550e8400-e29b-41d4-a716-446655440000  "))
                .isEqualTo("550e8400-e29b-41d4-a716-446655440000");

        assertThatThrownBy(() -> IdempotencyHeaders.validateAndNormalize(null))
                .isInstanceOf(InvalidIdempotencyKeyException.class)
                .extracting(ex -> ((InvalidIdempotencyKeyException) ex).getHttpStatus())
                .isEqualTo(HttpStatus.BAD_REQUEST);

        assertThatThrownBy(() -> IdempotencyHeaders.validateAndNormalize("   "))
                .isInstanceOf(InvalidIdempotencyKeyException.class);

        assertThatThrownBy(() -> IdempotencyHeaders.validateAndNormalize("a".repeat(129)))
                .isInstanceOf(InvalidIdempotencyKeyException.class);

        assertThatThrownBy(() -> IdempotencyHeaders.validateAndNormalize("invalid key with spaces"))
                .isInstanceOf(InvalidIdempotencyKeyException.class);
    }
}
