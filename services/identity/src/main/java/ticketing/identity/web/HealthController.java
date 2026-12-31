package ticketing.identity.web;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Connection;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.data.redis.connection.RedisConnection;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    private final DataSource dataSource;
    private final StringRedisTemplate redis;
    private final ConnectionFactory rabbit;

    public HealthController(DataSource dataSource, StringRedisTemplate redis, ConnectionFactory rabbit) {
        this.dataSource = dataSource;
        this.redis = redis;
        this.rabbit = rabbit;
    }

    @GetMapping({"/health/live", "/api/v1/identity/health/live"})
    public Map<String, String> live() {
        return Map.of("status", "ok");
    }

    @GetMapping({"/health/ready", "/api/v1/identity/health/ready"})
    public ResponseEntity<?> ready(HttpServletRequest request) {
        if (!postgresReady()) {
            return notReady(request);
        }
        if (!redisReady()) {
            return notReady(request);
        }
        if (!rabbitReady()) {
            return notReady(request);
        }
        return ResponseEntity.ok(Map.of("status", "ready"));
    }

    private ResponseEntity<ErrorEnvelope> notReady(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(new ErrorEnvelope("identity.unavailable", "service is not ready", RequestIds.from(request)));
    }

    private boolean postgresReady() {
        try (Connection connection = dataSource.getConnection();
             var statement = connection.createStatement()) {
            statement.execute("select 1");
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private boolean redisReady() {
        try (RedisConnection connection = redis.getConnectionFactory().getConnection()) {
            return "PONG".equalsIgnoreCase(connection.ping());
        } catch (Exception e) {
            return false;
        }
    }

    private boolean rabbitReady() {
        try (var connection = rabbit.createConnection()) {
            return connection.isOpen();
        } catch (Exception e) {
            return false;
        }
    }
}
