package ticketing.identity.web;

import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.springframework.http.MediaType;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
public class MetricsController {
    private final PrometheusMeterRegistry registry;

    public MetricsController(PrometheusMeterRegistry registry) {
        this.registry = registry;
    }

    @GetMapping(value = {"/metrics", "/api/v1/identity/metrics"}, produces = MediaType.TEXT_PLAIN_VALUE)
    public String metrics() {
        return registry.scrape();
    }
}
