package ticketing.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.app.CreateInvoice;
import ticketing.billing.domain.InvoiceStatus;
import ticketing.billing.web.ApiException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "billing.outbox-poll-ms=3600000",
        "billing.consumer-enabled=false",
        "billing.reconcile-delay=3600000",
        "billing.auth-disabled=true",
        "billing.fake-provider-webhook-secret=test-secret",
        "billing.callback-url=http://localhost:1/api/v1/billing/callbacks/fake"
    }
)
class InvoicePaymentIntegrationTests {
    @DynamicPropertySource
    static void fakeProvider(DynamicPropertyRegistry registry) {
        registry.add("billing.fake-provider-base-url", () -> FakeProvider.get().baseUrl());
    }

    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    CreateInvoice createInvoice;

    @Autowired
    InvoiceRepository invoices;

    @Autowired
    PaymentRepository payments;

    @Autowired
    ObjectMapper objectMapper;

    private final HttpClient client = HttpClient.newHttpClient();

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
    }

    @Test
    void zeroValueInvoiceSettlesWithoutProviderAndEmitsInvoiceSettled() {
        UUID orderId = UUID.randomUUID();
        UUID eventId = UUID.randomUUID();
        var invoice = createInvoice.handleOrderCreated(orderId, eventId, 0, "KES", true, null, Instant.now());

        assertThat(invoice.getStatus()).isEqualTo(InvoiceStatus.settled);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key='invoice.settled'", Integer.class))
            .isEqualTo(1);
        String payload = jdbc.queryForObject("SELECT payload::text FROM outbox WHERE routing_key='invoice.settled'", String.class);
        JsonNode node = objectMapper.readTree(payload);
        assertThat(node.path("data").path("invoice_id").asText()).isEqualTo(invoice.getId().toString());
        assertThat(node.path("data").path("order_id").asText()).isEqualTo(orderId.toString());
        assertThat(node.path("data").path("is_free").asBoolean()).isTrue();
    }

    @Test
    void paidInvoiceRendersFromVersionedTemplateAndEscapesHtml() throws Exception {
        UUID orderId = UUID.randomUUID();
        var invoice = createInvoice.handleOrderCreated(
            orderId, UUID.randomUUID(), 10000, "KES<script>", false, null, Instant.now()
        );

        HttpResponse<String> response = client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/billing/invoices/" + invoice.getId()))
                .GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertThat(response.statusCode()).isEqualTo(200);
        assertThat(response.headers().firstValue("Content-Type")).get().asString().contains("text/html");
        assertThat(response.body()).contains("INV-");
        assertThat(response.body()).contains("KES&lt;script&gt;");
        assertThat(response.body()).doesNotContain("KES<script>");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox", Integer.class)).isZero();
    }

    @Test
    void paidOrderBelowMinimumIsRejected() {
        assertThatThrownBy(() -> createInvoice.handleOrderCreated(
            UUID.randomUUID(), UUID.randomUUID(), 9999, "KES", false, null, Instant.now()
        ))
            .isInstanceOf(ApiException.class)
            .hasMessageContaining("below minimum");
        assertThat(invoices.count()).isZero();
    }

    @Test
    void startPaymentIsIdempotentAndPersistsPendingPayment() throws Exception {
        UUID orderId = UUID.randomUUID();
        createInvoice.handleOrderCreated(orderId, UUID.randomUUID(), 10000, "KES", false, null, Instant.now());
        Map<String, Object> body = new HashMap<>();
        body.put("order_id", orderId.toString());
        body.put("amount_cents", 10000);
        body.put("currency_code", "KES");
        body.put("provider", "fake");
        String key = UUID.randomUUID().toString();

        HttpResponse<String> first = postPayment(body, key);
        assertThat(first.statusCode()).isEqualTo(202);
        JsonNode firstBody = objectMapper.readTree(first.body());
        assertThat(firstBody.path("status").asText()).isEqualTo("pending");
        UUID paymentId = UUID.fromString(firstBody.path("id").asText());

        HttpResponse<String> second = postPayment(body, key);
        assertThat(second.statusCode()).isEqualTo(202);
        assertThat(objectMapper.readTree(second.body()).path("id").asText()).isEqualTo(paymentId.toString());
        assertThat(payments.count()).isEqualTo(1);
        assertThat(payments.findById(paymentId).orElseThrow().getProviderRef()).isNotBlank();
    }

    @Test
    void paymentRowIsCommittedBeforeProviderInitiation() throws Exception {
        UUID orderId = UUID.randomUUID();
        createInvoice.handleOrderCreated(orderId, UUID.randomUUID(), 10000, "KES", false, null, Instant.now());
        String baseUrl = FakeProvider.get().baseUrl();
        setSlowResponse(baseUrl, 1000);
        try {
            int before = fakePaymentCount(baseUrl);
            Map<String, Object> body = new HashMap<>();
            body.put("order_id", orderId.toString());
            body.put("amount_cents", 10000);
            body.put("currency_code", "KES");
            body.put("provider", "fake");
            HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/billing/payments"))
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
            var future = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());

            waitForProviderPayment(baseUrl, before);
            assertThat(future.isDone()).isFalse();
            Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM payments WHERE order_id = ?", Integer.class, orderId
            );
            assertThat(count).isEqualTo(1);
            String providerRef = jdbc.queryForObject(
                "SELECT provider_ref FROM payments WHERE order_id = ?", String.class, orderId
            );
            assertThat(providerRef).isNotBlank();
            assertThat(future.get(5, TimeUnit.SECONDS).statusCode()).isEqualTo(202);
        } finally {
            setSlowResponse(baseUrl, 0);
        }
    }

    private void waitForProviderPayment(String baseUrl, int before) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(5).toNanos();
        while (fakePaymentCount(baseUrl) <= before && System.nanoTime() < deadline) {
            Thread.sleep(20);
        }
        assertThat(fakePaymentCount(baseUrl)).isGreaterThan(before);
    }

    private int fakePaymentCount(String baseUrl) throws Exception {
        HttpResponse<String> response = client.send(
            HttpRequest.newBuilder(URI.create(baseUrl + "/v1/payments")).timeout(Duration.ofSeconds(2)).GET().build(),
            HttpResponse.BodyHandlers.ofString()
        );
        return objectMapper.readTree(response.body()).path("payments").size();
    }

    private void setSlowResponse(String baseUrl, int delayMs) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl + "/v1/config"))
            .timeout(Duration.ofSeconds(2))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString("{\"default_slow_response_ms\":" + delayMs + "}"))
            .build();
        assertThat(client.send(request, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(200);
    }

    private HttpResponse<String> postPayment(Map<String, Object> body, String key) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/billing/payments"))
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", key)
            .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
