package ticketing.billing.web;

import jakarta.servlet.http.HttpServletRequest;
import java.sql.Connection;
import java.util.Map;
import javax.sql.DataSource;
import org.springframework.amqp.rabbit.connection.ConnectionFactory;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class HealthController {
    private final DataSource dataSource;
    private final ConnectionFactory rabbit;

    public HealthController(DataSource dataSource, ConnectionFactory rabbit) {
        this.dataSource = dataSource;
        this.rabbit = rabbit;
    }

    @GetMapping({"/health/live", "/api/v1/billing/health/live"})
    public Map<String, String> live() {
        return Map.of("status", "ok");
    }

    @GetMapping({"/health/ready", "/api/v1/billing/health/ready"})
    public ResponseEntity<?> ready(HttpServletRequest request) {
        if (!postgresReady()) {
            return notReady(request);
        }
        if (!rabbitReady()) {
            return notReady(request);
        }
        return ResponseEntity.ok(Map.of("status", "ready"));
    }

    private ResponseEntity<ErrorEnvelope> notReady(HttpServletRequest request) {
        return ResponseEntity.status(HttpStatus.SERVICE_UNAVAILABLE)
            .body(new ErrorEnvelope("billing.unavailable", "service is not ready", RequestIds.from(request)));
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

    private boolean rabbitReady() {
        try (var connection = rabbit.createConnection()) {
            return connection.isOpen();
        } catch (Exception e) {
            return false;
        }
    }
}
