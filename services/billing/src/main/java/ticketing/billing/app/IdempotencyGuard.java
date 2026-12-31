package ticketing.billing.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import ticketing.billing.web.ApiException;
import tools.jackson.databind.ObjectMapper;

@Component
public class IdempotencyGuard {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public IdempotencyGuard(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public Optional<String> claim(String key, String endpoint, Object requestBody, Duration ttl) {
        if (key == null || key.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.idempotency_required", "Idempotency-Key is required");
        }
        byte[] hash = sha256(objectMapper.writeValueAsString(requestBody));
        int inserted = jdbc.update(
            "INSERT INTO idempotency_keys (key, endpoint, request_hash, expires_at) VALUES (?, ?, ?, now() + (? || ' milliseconds')::interval) ON CONFLICT (key) DO NOTHING",
            key,
            endpoint,
            hash,
            ttl.toMillis()
        );
        if (inserted == 1) {
            return Optional.empty();
        }
        List<Map<String, Object>> rows = jdbc.queryForList(
            "SELECT endpoint, request_hash, response_code, response_body::text AS response_body FROM idempotency_keys WHERE key = ? FOR UPDATE",
            key
        );
        if (rows.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "idempotency.in_progress", "request is still in progress");
        }
        Map<String, Object> row = rows.get(0);
        byte[] existingHash = (byte[]) row.get("request_hash");
        if (!endpoint.equals(row.get("endpoint")) || !MessageDigest.isEqual(hash, existingHash)) {
            throw new ApiException(HttpStatus.CONFLICT, "idempotency.key_mismatch", "idempotency key was used for a different request");
        }
        Object code = row.get("response_code");
        Object body = row.get("response_body");
        if (code == null || body == null) {
            throw new ApiException(HttpStatus.CONFLICT, "idempotency.in_progress", "request is still in progress");
        }
        return Optional.of(body.toString());
    }

    public void store(String key, int status, Object responseBody) {
        jdbc.update(
            "UPDATE idempotency_keys SET response_code = ?, response_body = ?::jsonb WHERE key = ?",
            status,
            objectMapper.writeValueAsString(responseBody),
            key
        );
    }

    private static byte[] sha256(String value) {
        try {
            return MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8));
        } catch (Exception e) {
            throw new IllegalStateException("SHA-256 unavailable", e);
        }
    }
}
