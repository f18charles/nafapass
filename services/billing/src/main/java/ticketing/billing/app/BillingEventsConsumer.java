package ticketing.billing.app;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.amqp.core.Message;
import org.springframework.amqp.core.MessageBuilder;
import org.springframework.amqp.core.MessageDeliveryMode;
import org.springframework.amqp.rabbit.annotation.RabbitListener;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.stereotype.Component;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.config.RabbitConfig;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Component
public class BillingEventsConsumer {
    private static final Logger log = LoggerFactory.getLogger(BillingEventsConsumer.class);
    private static final String RETRY_COUNT_HEADER = "x-retry-count";
    private static final String ATTEMPTS_HEADER = "x-attempts";
    private static final String ERROR_HEADER = "x-error";

    private final ObjectMapper objectMapper;
    private final BillingEventProcessor processor;
    private final RabbitTemplate rabbit;
    private final BillingProperties properties;

    public BillingEventsConsumer(
        ObjectMapper objectMapper,
        BillingEventProcessor processor,
        RabbitTemplate rabbit,
        BillingProperties properties
    ) {
        this.objectMapper = objectMapper;
        this.processor = processor;
        this.rabbit = rabbit;
        this.properties = properties;
    }

    @RabbitListener(queues = RabbitConfig.QUEUE, autoStartup = "${billing.consumer-enabled:true}")
    public void onMessage(Message message) {
        JsonNode envelope;
        try {
            envelope = objectMapper.readTree(message.getBody());
        } catch (Exception e) {
            log.warn("billing event payload is malformed; dead-lettering");
            deadLetter(message, 1, "malformed_payload");
            return;
        }
        try {
            processor.handleEnvelope(envelope);
        } catch (RuntimeException e) {
            int attempts = retryCount(message) + 1;
            if (attempts >= properties.getConsumerMaxAttempts()) {
                log.warn("billing event retry limit reached; dead-lettering attempts={}", attempts);
                deadLetter(message, attempts, errorText(e));
                return;
            }
            log.warn("billing event handling failed; scheduling retry attempt={}", attempts);
            sleep(retryDelayMillis(attempts));
            retry(message, attempts);
        }
    }

    public static long retryDelayMillis(int attempts) {
        int exponent = Math.max(0, Math.min(attempts - 1, 4));
        return Math.min(5_000L, 500L << exponent);
    }

    private void sleep(long millis) {
        try {
            Thread.sleep(millis);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    private void retry(Message message, int attempts) {
        Message retried = MessageBuilder.fromMessage(message)
            .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
            .setHeader(RETRY_COUNT_HEADER, attempts)
            .build();
        rabbit.send("", RabbitConfig.QUEUE, retried);
    }

    private void deadLetter(Message message, int attempts, String error) {
        Message dead = MessageBuilder.fromMessage(message)
            .setDeliveryMode(MessageDeliveryMode.PERSISTENT)
            .setHeader(ATTEMPTS_HEADER, attempts)
            .setHeader(ERROR_HEADER, error)
            .build();
        rabbit.send(properties.getRabbitmqDlqExchange(), properties.getRabbitmqDlqRoutingKey(), dead);
    }

    private int retryCount(Message message) {
        Object value = message.getMessageProperties().getHeader(RETRY_COUNT_HEADER);
        if (value instanceof Number number) {
            return number.intValue();
        }
        if (value != null) {
            try {
                return Integer.parseInt(value.toString());
            } catch (NumberFormatException ignored) {
                return 0;
            }
        }
        return 0;
    }

    private String errorText(RuntimeException e) {
        String message = e.getMessage();
        return message == null || message.isBlank() ? e.getClass().getSimpleName() : message;
    }
}
