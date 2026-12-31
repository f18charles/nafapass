package ticketing.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import org.junit.jupiter.api.Test;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = "identity.password.bcrypt-strength=4"
)
class IdentityScaffoldTests {
    @LocalServerPort
    int port;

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

        HttpResponse<String> prefixed = get("/api/v1/identity/health/live", null);
        assertThat(prefixed.statusCode()).isEqualTo(200);
    }

    @Test
    void unknownRouteUsesStandardErrorEnvelope() throws Exception {
        HttpResponse<String> response = get("/api/v1/identity/does-not-exist", null);
        assertThat(response.statusCode()).isEqualTo(401);
        assertThat(response.body()).contains("\"code\":\"identity.unauthenticated\"");
        assertThat(response.body()).contains("\"request_id\":");
    }

    private HttpResponse<String> get(String path, String requestId) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (requestId != null) {
            builder.header("X-Request-Id", requestId);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
