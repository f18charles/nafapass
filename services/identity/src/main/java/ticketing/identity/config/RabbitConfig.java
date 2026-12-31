package ticketing.identity.config;

import java.net.URI;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import org.springframework.amqp.core.TopicExchange;
import org.springframework.amqp.rabbit.connection.CachingConnectionFactory;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.amqp.rabbit.core.RabbitAdmin;
import org.springframework.amqp.rabbit.core.RabbitTemplate;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

@Configuration
public class RabbitConfig {
    @Bean
    public ConnectionFactory rabbitConnectionFactory(IdentityProperties properties) {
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
    public TopicExchange eventsExchange(IdentityProperties properties) {
        return new TopicExchange(properties.getRabbitmqExchange(), true, false);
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
