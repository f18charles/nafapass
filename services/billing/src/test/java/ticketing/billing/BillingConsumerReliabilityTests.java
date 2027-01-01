package ticketing.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.core.MessageProperties;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import ticketing.billing.app.BillingEventsConsumer;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.config.RabbitConfig;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.NONE,
    properties = {
        "billing.outbox-poll-ms=3600000",
        "billing.consumer-enabled=false",
        "billing.reconcile-delay=3600000",
        "billing.auth-disabled=true"
    }
)
class BillingConsumerReliabilityTests {
    @Autowired BillingEventsConsumer consumer;
    @Autowired BillingProperties properties;
    @Autowired JdbcTemplate jdbc;
    @Autowired RabbitTemplate rabbit;
    @Autowired RabbitAdmin rabbitAdmin;
    @Autowired ObjectMapper objectMapper;

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM callbacks");
        jdbc.update("DELETE FROM refunds");
        jdbc.update("DELETE FROM payments");
        jdbc.update("DELETE FROM payouts");
        jdbc.update("DELETE FROM deposits");
        jdbc.update("DELETE FROM invoices");
        jdbc.update("DELETE FROM outbox");
        jdbc.update("DELETE FROM inbox");
        jdbc.update("DELETE FROM idempotency_keys");
        jdbc.update("DELETE FROM cancelled_events");
        rabbitAdmin.purgeQueue(RabbitConfig.QUEUE);
        rabbitAdmin.purgeQueue(properties.getRabbitmqDlqQueue());
    }

    @AfterEach
    void removeFailOnceTrigger() {
        jdbc.execute("DROP TRIGGER IF EXISTS test_fail_once_invoice ON invoices");
        jdbc.execute("DROP FUNCTION IF EXISTS test_fail_once_invoice()");
        jdbc.execute("DROP SEQUENCE IF EXISTS test_fail_once_seq");
    }

    @Test
    void handlerFailureRollsBackInboxAndRetriedDeliverySucceeds() throws Exception {
        UUID messageId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        byte[] payload = orderCreated(messageId, orderId, eventId);
        installFailOnceTrigger();

        consumer.onMessage(message(payload));

        assertThat(count("SELECT count(*) FROM inbox WHERE message_id = ?", messageId)).isZero();
        assertThat(count("SELECT count(*) FROM invoices")).isZero();
        Message retry = rabbit.receive(RabbitConfig.QUEUE, 2000);
        assertThat(retry).isNotNull();
        assertThat(((Number) retry.getMessageProperties().getHeader("x-retry-count")).intValue()).isEqualTo(1);
        assertThat(retry.getBody()).isEqualTo(payload);

        consumer.onMessage(retry);

        assertThat(count("SELECT count(*) FROM inbox WHERE message_id = ?", messageId)).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM invoices")).isEqualTo(1);
        assertThat(rabbit.receive(RabbitConfig.QUEUE, 200)).isNull();
    }

    @Test
    void permanentFailureIsDeadLetteredAfterFiveAttempts() throws Exception {
        UUID messageId = UUID.randomUUID();
        byte[] payload = objectMapper.writeValueAsBytes(Map.of(
            "message_id", messageId.toString(),
            "event_type", "order.created",
            "data", Map.of(
                "order_id", "not-a-uuid",
                "event_id", UUID.randomUUID().toString(),
                "total_cents", 10000,
                "currency_code", "KES",
                "is_free", false
            )
        ));
        Message current = message(payload);
        for (int attempt = 1; attempt < 5; attempt++) {
            consumer.onMessage(current);
            assertThat(count("SELECT count(*) FROM inbox")).isZero();
            current = rabbit.receive(RabbitConfig.QUEUE, 2000);
            assertThat(current).isNotNull();
            assertThat(((Number) current.getMessageProperties().getHeader("x-retry-count")).intValue())
                .isEqualTo(attempt);
            assertThat(current.getBody()).isEqualTo(payload);
        }

        consumer.onMessage(current);

        Message dead = rabbit.receive(properties.getRabbitmqDlqQueue(), 2000);
        assertThat(dead).isNotNull();
        assertThat(dead.getBody()).isEqualTo(payload);
        assertThat(((Number) dead.getMessageProperties().getHeader("x-attempts")).intValue()).isEqualTo(5);
        Object errorHeader = dead.getMessageProperties().getHeader("x-error");
        org.junit.jupiter.api.Assertions.assertTrue(String.valueOf(errorHeader).length() > 0);
        assertThat(count("SELECT count(*) FROM inbox")).isZero();
        assertThat(rabbit.receive(RabbitConfig.QUEUE, 200)).isNull();
    }

    @Test
    void malformedPayloadIsDeadLetteredImmediately() {
        byte[] payload = "{not-json".getBytes(StandardCharsets.UTF_8);

        consumer.onMessage(message(payload));

        Message dead = rabbit.receive(properties.getRabbitmqDlqQueue(), 2000);
        assertThat(dead).isNotNull();
        assertThat(dead.getBody()).isEqualTo(payload);
        assertThat(((Number) dead.getMessageProperties().getHeader("x-attempts")).intValue()).isEqualTo(1);
        Object errorHeader = dead.getMessageProperties().getHeader("x-error");
        org.junit.jupiter.api.Assertions.assertEquals("malformed_payload", String.valueOf(errorHeader));
        assertThat(rabbit.receive(RabbitConfig.QUEUE, 200)).isNull();
    }

    private byte[] orderCreated(UUID messageId, UUID orderId, UUID eventId) throws Exception {
        Map<String, Object> data = new HashMap<>();
        data.put("order_id", orderId.toString());
        data.put("event_id", eventId.toString());
        data.put("total_cents", 10000);
        data.put("currency_code", "KES");
        data.put("is_free", false);
        return objectMapper.writeValueAsBytes(Map.of(
            "message_id", messageId.toString(),
            "event_type", "order.created",
            "data", data
        ));
    }

    private int count(String sql, Object... args) {
        Integer value = jdbc.queryForObject(sql, Integer.class, args);
        return value == null ? 0 : value;
    }

    private Message message(byte[] payload) {
        return MessageBuilder.withBody(payload)
            .setContentType(MessageProperties.CONTENT_TYPE_JSON)
            .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
            .build();
    }

    private void installFailOnceTrigger() {
        jdbc.execute("CREATE SEQUENCE test_fail_once_seq");
        jdbc.execute("""
            CREATE FUNCTION test_fail_once_invoice() RETURNS trigger LANGUAGE plpgsql AS $$
            BEGIN
              IF nextval('test_fail_once_seq') = 1 THEN
                RAISE EXCEPTION 'simulated first invoice failure';
              END IF;
              RETURN NEW;
            END $$;
            """);
        jdbc.execute(
            "CREATE TRIGGER test_fail_once_invoice BEFORE INSERT ON invoices "
                + "FOR EACH ROW EXECUTE FUNCTION test_fail_once_invoice()"
        );
    }
}
