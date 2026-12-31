package ticketing.identity.adapter.messaging;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Component;
import tools.jackson.databind.ObjectMapper;

@Component
public class OutboxWriter {
    private final JdbcTemplate jdbc;
    private final ObjectMapper objectMapper;

    public OutboxWriter(JdbcTemplate jdbc, ObjectMapper objectMapper) {
        this.jdbc = jdbc;
        this.objectMapper = objectMapper;
    }

    public void writeMessageRequested(
        String recipient,
        String channel,
        String template,
        Map<String, Object> payload,
        Instant expiresAt,
        String aggregateId,
        String requestId,
        Instant now
    ) {
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("recipient", recipient);
        data.put("channel", channel);
        data.put("template", template);
        data.put("payload", payload == null ? Map.of() : payload);
        data.put("expires_at", DateTimeFormatter.ISO_INSTANT.format(expiresAt));

        Map<String, Object> envelope = new LinkedHashMap<>();
        envelope.put("message_id", UUID.randomUUID().toString());
        envelope.put("event_type", "message.requested");
        envelope.put("version", 1);
        envelope.put("occurred_at", DateTimeFormatter.ISO_INSTANT.format(now));
        if (requestId != null && !requestId.isBlank()) {
            envelope.put("request_id", requestId);
        }
        envelope.put("aggregate_id", aggregateId);
        envelope.put("aggregate_version", 1);
        envelope.put("data", data);

        Map<String, Object> headers = new LinkedHashMap<>();
        if (requestId != null && !requestId.isBlank()) {
            headers.put("request_id", requestId);
        }

        jdbc.update(
            "INSERT INTO outbox (routing_key, payload, headers) VALUES (?, ?::jsonb, ?::jsonb)",
            "message.requested",
            objectMapper.writeValueAsString(envelope),
            objectMapper.writeValueAsString(headers)
        );
    }
}
