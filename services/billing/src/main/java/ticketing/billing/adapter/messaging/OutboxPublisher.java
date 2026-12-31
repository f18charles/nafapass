package ticketing.billing.adapter.messaging;

import io.micrometer.core.instrument.Gauge;
import io.micrometer.core.instrument.MeterRegistry;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;
import ticketing.billing.config.BillingProperties;

@Component
public class OutboxPublisher {
    private static final Logger log = LoggerFactory.getLogger(OutboxPublisher.class);

    private final JdbcTemplate jdbc;
    private final RabbitTemplate rabbit;
    private final BillingProperties properties;

    public OutboxPublisher(JdbcTemplate jdbc, RabbitTemplate rabbit, BillingProperties properties, MeterRegistry registry) {
        this.jdbc = jdbc;
        this.rabbit = rabbit;
        this.properties = properties;
        Gauge.builder("outbox_backlog", this, publisher -> publisher.backlog())
            .description("Number of unpublished outbox messages.")
            .tag("topic", "billing")
            .register(registry);
    }

    private double backlog() {
        try {
            Integer count = jdbc.queryForObject("SELECT count(*) FROM outbox WHERE published_at IS NULL", Integer.class);
            return count == null ? 0 : count;
        } catch (Exception e) {
            return 0;
        }
    }

    @Scheduled(fixedDelayString = "${billing.outbox-poll-ms:500}")
    public void publishPending() {
        List<OutboxRow> rows = jdbc.query(
            "SELECT id, routing_key, payload::text, attempts FROM outbox WHERE published_at IS NULL ORDER BY created_at ASC LIMIT 50",
            (rs, rowNum) -> new OutboxRow(
                rs.getLong("id"),
                rs.getString("routing_key"),
                rs.getString("payload"),
                rs.getInt("attempts")
            )
        );
        for (OutboxRow row : rows) {
            try {
                Message message = MessageBuilder.withBody(row.payload().getBytes(StandardCharsets.UTF_8))
                    .setContentType(MessageProperties.CONTENT_TYPE_JSON)
                    .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
                    .build();
                rabbit.send(properties.getRabbitmqExchange(), row.routingKey(), message);
                jdbc.update("UPDATE outbox SET published_at = now() WHERE id = ?", row.id());
            } catch (Exception e) {
                log.warn("outbox publish failed id={} attempts={}", row.id(), row.attempts() + 1);
                jdbc.update("UPDATE outbox SET attempts = attempts + 1 WHERE id = ?", row.id());
            }
        }
    }

    private record OutboxRow(long id, String routingKey, String payload, int attempts) {}
}
