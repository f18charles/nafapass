package ticketing.billing.config;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.springframework.amqp.core.Binding;
import org.springframework.amqp.core.BindingBuilder;
import org.springframework.amqp.core.Queue;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitConfig {
    public static final String QUEUE = "billing.events";

    @Bean
    public ConnectionFactory rabbitConnectionFactory(BillingProperties properties) {
        URI uri = URI.create(properties.getRabbitmqUrl());
        CachingConnectionFactory factory = new CachingConnectionFactory();
        factory.setHost(uri.getHost() == null ? "localhost" : uri.getHost());
        factory.setPort(uri.getPort() > 0 ? uri.getPort() : 5672);
        if (uri.getUserInfo() != null && !uri.getUserInfo().isEmpty()) {
            String[] parts = uri.getUserInfo().split(":", 2);
            factory.setUsername(URLDecoder.decode(parts[0], StandardCharsets.UTF_8));
            if (parts.length > 1) {
                factory.setPassword(URLDecoder.decode(parts[1], StandardCharsets.UTF_8));
            }
        }
        String path = uri.getPath();
        if (path == null || path.isEmpty() || path.equals("/")) {
            factory.setVirtualHost("/");
        } else {
            factory.setVirtualHost(URLDecoder.decode(path.substring(1), StandardCharsets.UTF_8));
        }
        return factory;
    }

    @Bean
    public TopicExchange billingExchange(BillingProperties properties) {
        return new TopicExchange(properties.getRabbitmqExchange(), true, false);
    }

    @Bean
    public Queue billingQueue() {
        return new Queue(QUEUE, true);
    }

    @Bean
    public TopicExchange billingDlqExchange(BillingProperties properties) {
        return new TopicExchange(properties.getRabbitmqDlqExchange(), true, false);
    }

    @Bean
    public Queue billingDlqQueue(BillingProperties properties) {
        return new Queue(properties.getRabbitmqDlqQueue(), true);
    }

    @Bean
    public Binding billingDlqBinding(Queue billingDlqQueue, TopicExchange billingDlqExchange, BillingProperties properties) {
        return BindingBuilder.bind(billingDlqQueue).to(billingDlqExchange).with(properties.getRabbitmqDlqRoutingKey());
    }

    @Bean
    public Binding orderCreatedBinding(Queue billingQueue, TopicExchange billingExchange) {
        return BindingBuilder.bind(billingQueue).to(billingExchange).with("order.created");
    }

    @Bean
    public Binding orderRejectedBinding(Queue billingQueue, TopicExchange billingExchange) {
        return BindingBuilder.bind(billingQueue).to(billingExchange).with("order.rejected");
    }

    @Bean
    public Binding eventCancelledBinding(Queue billingQueue, TopicExchange billingExchange) {
        return BindingBuilder.bind(billingQueue).to(billingExchange).with("event.cancelled");
    }

    @Bean
    public Binding eventCompletedBinding(Queue billingQueue, TopicExchange billingExchange) {
        return BindingBuilder.bind(billingQueue).to(billingExchange).with("event.completed");
    }

    @Bean
    public RabbitAdmin rabbitAdmin(ConnectionFactory connectionFactory) {
        return new RabbitAdmin(connectionFactory);
    }

    @Bean
    public RabbitTemplate rabbitTemplate(ConnectionFactory connectionFactory) {
        return new RabbitTemplate(connectionFactory);
    }
}
