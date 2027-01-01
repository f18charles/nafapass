package ticketing.billing.app;

import java.time.Instant;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.JsonNode;

@Service
public class BillingEventProcessor {
    private static final Logger log = LoggerFactory.getLogger(BillingEventProcessor.class);

    private final JdbcTemplate jdbc;
    private final CreateInvoice createInvoice;
    private final CancelEventFunds cancelEventFunds;
    private final SettlePayout settlePayout;

    public BillingEventProcessor(
        JdbcTemplate jdbc,
        CreateInvoice createInvoice,
        CancelEventFunds cancelEventFunds,
        SettlePayout settlePayout
    ) {
        this.jdbc = jdbc;
        this.createInvoice = createInvoice;
        this.cancelEventFunds = cancelEventFunds;
        this.settlePayout = settlePayout;
    }

    @Transactional
    public void handleEnvelope(JsonNode envelope) {
        UUID messageId = UUID.fromString(envelope.path("message_id").asText());
        String eventType = envelope.path("event_type").asText();
        int inserted = jdbc.update(
            "INSERT INTO inbox (message_id, consumer) VALUES (?, ?) ON CONFLICT (message_id) DO NOTHING",
            messageId,
            "billing." + eventType.replace('.', '_') + "_consumer"
        );
        if (inserted == 0) {
            return;
        }
        JsonNode data = envelope.path("data");
        String requestId = envelope.hasNonNull("request_id") ? envelope.path("request_id").asText() : null;
        Instant now = Instant.now();
        switch (eventType) {
            case "order.created" -> createInvoice.handleOrderCreated(
                UUID.fromString(data.path("order_id").asText()),
                UUID.fromString(data.path("event_id").asText()),
                data.path("total_cents").asLong(),
                data.path("currency_code").asText(),
                data.path("is_free").asBoolean(),
                requestId,
                now
            );
            case "order.rejected" -> cancelEventFunds.handleOrderRejected(
                UUID.fromString(data.path("order_id").asText()),
                data.path("reason").asText(),
                requestId,
                now
            );
            case "event.cancelled" -> {
                boolean settled = cancelEventFunds.handleEventCancelled(
                    UUID.fromString(data.path("event_id").asText()),
                    data.path("reason").asText(),
                    requestId,
                    now
                );
                if (!settled) {
                    log.warn("event cancellation blocked after payout event_id={}", data.path("event_id").asText());
                }
            }
            case "event.completed" -> settlePayout.handleEventCompleted(
                UUID.fromString(data.path("event_id").asText()),
                requestId,
                now
            );
            default -> log.warn("unhandled billing event type={}", eventType);
        }
    }
}
