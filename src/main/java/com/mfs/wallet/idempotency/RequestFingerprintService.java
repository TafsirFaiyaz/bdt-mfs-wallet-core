package com.mfs.wallet.idempotency;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.MapperFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.datatype.jsr310.JavaTimeModule;
import org.springframework.stereotype.Service;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Produces deterministic SHA-256 request fingerprints from canonicalized
 * HTTP method, request path, and recursively key-sorted JSON payloads.
 *
 * <p>Identical semantic payloads with different JSON property ordering or whitespace
 * always hash to the exact same 64-character lowercase hexadecimal digest.
 */
@Service
public class RequestFingerprintService {

    private static final HexFormat HEX = HexFormat.of();
    private final ObjectMapper canonicalMapper;

    public RequestFingerprintService() {
        this.canonicalMapper = JsonMapper.builder()
                .addModule(new JavaTimeModule())
                .configure(MapperFeature.SORT_PROPERTIES_ALPHABETICALLY, true)
                .configure(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS, true)
                .configure(SerializationFeature.WRITE_DATES_AS_TIMESTAMPS, false)
                .build();
    }

    public String fingerprint(String httpMethod, String requestPath, Object requestPayload) {
        Objects.requireNonNull(httpMethod, "httpMethod must not be null");
        Objects.requireNonNull(requestPath, "requestPath must not be null");

        JsonNode tree = requestPayload != null
                ? canonicalMapper.valueToTree(requestPayload)
                : canonicalMapper.nullNode();
        return sha256Hex(buildCanonicalInput(httpMethod, requestPath, canonicalizeJsonNode(tree)));
    }

    public String fingerprintRawJson(String httpMethod, String requestPath, String rawJsonBody) {
        Objects.requireNonNull(httpMethod, "httpMethod must not be null");
        Objects.requireNonNull(requestPath, "requestPath must not be null");

        try {
            JsonNode tree = (rawJsonBody == null || rawJsonBody.isBlank())
                    ? canonicalMapper.nullNode()
                    : canonicalMapper.readTree(rawJsonBody);
            return sha256Hex(buildCanonicalInput(httpMethod, requestPath, canonicalizeJsonNode(tree)));
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("Unable to canonicalize raw JSON request payload", ex);
        }
    }

    public String canonicalize(Object requestPayload) {
        JsonNode tree = requestPayload != null
                ? canonicalMapper.valueToTree(requestPayload)
                : canonicalMapper.nullNode();
        return canonicalizeJsonNode(tree);
    }

    private String canonicalizeJsonNode(JsonNode node) {
        JsonNode sorted = sortRecursively(node);
        try {
            return canonicalMapper.writeValueAsString(sorted);
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("Failed to serialize canonical JSON payload", ex);
        }
    }

    private JsonNode sortRecursively(JsonNode node) {
        if (node == null || node.isNull()) {
            return canonicalMapper.nullNode();
        }
        if (node.isObject()) {
            TreeMap<String, JsonNode> sortedFields = new TreeMap<>();
            var fields = node.fields();
            while (fields.hasNext()) {
                Map.Entry<String, JsonNode> entry = fields.next();
                sortedFields.put(entry.getKey(), sortRecursively(entry.getValue()));
            }
            ObjectNode objectNode = canonicalMapper.createObjectNode();
            for (Map.Entry<String, JsonNode> entry : sortedFields.entrySet()) {
                objectNode.set(entry.getKey(), entry.getValue());
            }
            return objectNode;
        }
        if (node.isArray()) {
            ArrayNode arrayNode = canonicalMapper.createArrayNode();
            for (JsonNode element : node) {
                arrayNode.add(sortRecursively(element));
            }
            return arrayNode;
        }
        return node;
    }

    private String buildCanonicalInput(String httpMethod, String requestPath, String canonicalJson) {
        String normalizedMethod = httpMethod.trim().toUpperCase(Locale.ROOT);
        String normalizedPath = normalizePath(requestPath);
        return normalizedMethod + "\n" + normalizedPath + "\n" + canonicalJson;
    }

    private String normalizePath(String path) {
        String trimmed = path.trim();
        if (trimmed.length() > 1 && trimmed.endsWith("/")) {
            return trimmed.substring(0, trimmed.length() - 1);
        }
        return trimmed;
    }

    private String sha256Hex(String input) {
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            byte[] hash = digest.digest(input.getBytes(StandardCharsets.UTF_8));
            return HEX.formatHex(hash);
        } catch (NoSuchAlgorithmException ex) {
            throw new IllegalStateException("SHA-256 algorithm unavailable in JVM", ex);
        }
    }
}
