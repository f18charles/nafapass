package ticketing.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "billing.outbox-poll-ms=3600000",
        "billing.consumer-enabled=false",
        "billing.reconcile-delay=3600000",
        "billing.auth-disabled=true",
        "billing.fake-provider-webhook-secret=test-secret"
    }
)
class BillingScaffoldTests {
    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void liveReadyMetricsAndRequestIdWork() throws Exception {
        HttpResponse<String> live = get("/health/live", "11111111-1111-4111-8111-111111111111");
        assertThat(live.statusCode()).isEqualTo(200);
        assertThat(live.body()).contains("\"status\":\"ok\"");
        assertThat(live.headers().firstValue("X-Request-Id"))
            .contains("11111111-1111-4111-8111-111111111111");

        HttpResponse<String> ready = get("/health/ready", null);
        assertThat(ready.statusCode()).isEqualTo(200);
        assertThat(ready.headers().firstValue("X-Request-Id")).isPresent();

        HttpResponse<String> metrics = get("/metrics", null);
        assertThat(metrics.statusCode()).isEqualTo(200);
        assertThat(metrics.body()).contains("http_requests_total");

        assertThat(get("/api/v1/billing/health/live", null).statusCode()).isEqualTo(200);
    }

    @Test
    void migrationCreatesRequiredTablesAndUnknownRouteUsesErrorEnvelope() throws Exception {
        for (String table : new String[] {
            "invoices", "payments", "refunds", "payouts", "deposits", "outbox", "inbox",
            "idempotency_keys", "callbacks", "cancelled_events"
        }) {
            Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM information_schema.tables WHERE table_schema='billing' AND table_name=?",
                Integer.class,
                table
            );
            assertThat(count).as("table " + table).isEqualTo(1);
        }

        HttpResponse<String> response = get("/api/v1/billing/does-not-exist", null);
        assertThat(response.statusCode()).isEqualTo(404);
        assertThat(response.body()).contains("\"code\":\"billing.not_found\"");
        assertThat(response.body()).contains("\"request_id\":");
    }

    @Test
    void configuredProvidersAreListedAndUnconfiguredProviderIsRejected() throws Exception {
        HttpResponse<String> providers = get("/api/v1/billing/payment-providers", null);
        assertThat(providers.statusCode()).isEqualTo(200);
        assertThat(providers.body()).contains("\"fake\"").doesNotContain("\"mpesa\"").doesNotContain("\"card\"");

        String body = """
            {
              "order_id": "11111111-1111-4111-8111-111111111111",
              "amount_cents": 10000,
              "currency_code": "KES",
              "provider": "mpesa"
            }
            """;
        HttpResponse<String> payment = client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/billing/payments"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", "provider-check-key")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertThat(payment.statusCode()).isEqualTo(400);
        assertThat(payment.body()).contains("\"code\":\"billing.provider_not_configured\"");
    }

    private HttpResponse<String> get(String path, String requestId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (requestId != null) {
            builder.header("X-Request-Id", requestId);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
