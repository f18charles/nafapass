package ticketing.identity.web;

import io.micrometer.core.instrument.Counter;
import io.micrometer.core.instrument.MeterRegistry;
import io.micrometer.core.instrument.Timer;
import java.time.Duration;
import org.springframework.stereotype.Component;

@Component
public class MetricsRecorder {
    private final MeterRegistry registry;

    public MetricsRecorder(MeterRegistry registry) {
        this.registry = registry;
    }

    public void recordRequest(String method, String path, int status, long nanos) {
        Counter.builder("http_requests_total")
            .description("Total HTTP requests by method, path and status.")
            .tags("method", method, "path", path, "status", Integer.toString(status))
            .register(registry)
            .increment();
        Timer.builder("http_request_duration_seconds")
            .description("HTTP request duration in seconds.")
            .tags("method", method, "path", path)
            .register(registry)
            .record(Duration.ofNanos(nanos));
    }

    public void incrementDomain(String entity, String action) {
        Counter.builder("domain_" + entity + "_total")
            .tags("entity", entity, "action", action)
            .register(registry)
            .increment();
    }
}
