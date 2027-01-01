package ticketing.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.Map;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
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
import ticketing.billing.adapter.persistence.RefundRepository;
import ticketing.billing.app.CreateInvoice;
import ticketing.billing.app.HandleCallback;
import ticketing.billing.app.ReconcilePayments;
import ticketing.billing.domain.Payment;
import ticketing.billing.domain.PaymentStatus;
import ticketing.billing.domain.RefundStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "billing.outbox-poll-ms=3600000",
        "billing.consumer-enabled=false",
        "billing.reconcile-delay=3600000",
        "billing.reconcile-min-age=PT0S",
        "billing.auth-disabled=true",
        "billing.fake-provider-webhook-secret=test-secret",
        "billing.callback-url=http://localhost:1/api/v1/billing/callbacks/fake"
    }
)
class CallbackReconciliationIntegrationTests {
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
    HandleCallback handleCallback;

    @Autowired
    ReconcilePayments reconcilePayments;

    @Autowired
    PaymentRepository payments;

    @Autowired
    InvoiceRepository invoices;

    @Autowired
    RefundRepository refunds;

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
    void duplicateCallbackFiveTimesSettlesOnceAndEmitsOnce() throws Exception {
        UUID orderId = createAndPayInvoice();
        String providerRef = startFakePayment(orderId, "key-dup");
        String body = callbackBody(providerRef, "succeeded", 10000);

        for (int i = 0; i < 5; i++) {
            HttpResponse<String> response = postCallback(body, sign(body, FakeProvider.SECRET));
            assertThat(response.statusCode()).isEqualTo(200);
        }

        assertThat(invoices.findByOrderId(orderId).orElseThrow().getStatus().name()).isEqualTo("settled");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM payments WHERE order_id = ? AND status = 'succeeded'", Integer.class, orderId))
            .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key = 'payment.succeeded'", Integer.class))
            .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM callbacks WHERE payment_ref = ?", Integer.class, providerRef))
            .isEqualTo(1);
    }

    @Test
    void failedCallbackIsReportedByPaymentStatusAndAllowsSafeRetry() throws Exception {
        UUID orderId = createAndPayInvoice();
        String providerRef = startFakePayment(orderId, "key-fail");
        UUID paymentId = payments.findByProviderRef(providerRef).orElseThrow().getId();
        String body = callbackBody(providerRef, "failed", 10000);

        assertThat(postCallback(body, sign(body, FakeProvider.SECRET)).statusCode()).isEqualTo(200);

        HttpResponse<String> status = client.send(
            HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/billing/payments/" + paymentId))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertThat(status.statusCode()).isEqualTo(200);
        assertThat(objectMapper.readTree(status.body()).path("status").asText()).isEqualTo("failed");
        assertThat(invoices.findByOrderId(orderId).orElseThrow().getStatus().name()).isEqualTo("open");

        String retryRef = startFakePayment(orderId, "key-retry");
        assertThat(retryRef).isNotBlank().isNotEqualTo(providerRef);
        assertThat(payments.findByOrderId(orderId)).hasSize(2);
    }

    @Test
    void forgedAndWrongAmountCallbacksNeverMarkPaid() throws Exception {
        UUID orderId = createAndPayInvoice();
        var invoice = invoices.findByOrderId(orderId).orElseThrow();
        String providerRef = "forged-" + UUID.randomUUID();
        Payment payment = Payment.pendingInvoice(
            invoice.getId(), orderId, "fake", 10000, "KES", null, "session", "test-owner", Instant.now()
        );
        payment.setProviderRef(providerRef, Instant.now());
        payments.save(payment);
        String body = callbackBody(providerRef, "succeeded", 10000);

        HttpResponse<String> forged = postCallback(body, "forged-signature");
        assertThat(forged.statusCode()).isEqualTo(400);
        assertThat(payments.findByProviderRef(providerRef).orElseThrow().getStatus()).isEqualTo(PaymentStatus.pending);

        String wrong = callbackBody(providerRef, "succeeded", 10001);
        HttpResponse<String> wrongResponse = postCallback(wrong, sign(wrong, FakeProvider.SECRET));
        assertThat(wrongResponse.statusCode()).isEqualTo(200);
        assertThat(payments.findByProviderRef(providerRef).orElseThrow().getStatus()).isEqualTo(PaymentStatus.pending);
        assertThat(invoices.findByOrderId(orderId).orElseThrow().getStatus().name()).isEqualTo("open");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox", Integer.class)).isZero();
        assertThat(jdbc.queryForObject("SELECT count(*) FROM callbacks WHERE outcome = 'wrong_amount'", Integer.class))
            .isEqualTo(1);
    }

    @Test
    void earlyCallbackIsStoredAndMatchedLater() throws Exception {
        UUID orderId = UUID.randomUUID();
        var invoice = createInvoice.handleOrderCreated(orderId, UUID.randomUUID(), 10000, "KES", false, null, Instant.now());
        String ref = "early-" + UUID.randomUUID();
        String body = callbackBody(ref, "succeeded", 10000);

        HttpResponse<String> early = postCallback(body, sign(body, FakeProvider.SECRET));
        assertThat(early.statusCode()).isEqualTo(200);
        assertThat(jdbc.queryForObject("SELECT outcome FROM callbacks WHERE payment_ref = ?", String.class, ref))
            .isEqualTo("pending_match");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox", Integer.class)).isZero();

        Payment payment = Payment.pendingInvoice(invoice.getId(), orderId, "fake", 10000, "KES", null, "session", "test-owner", Instant.now());
        payment.setProviderRef(ref, Instant.now());
        payments.save(payment);
        handleCallback.matchEarlyCallbacks("fake", ref, Instant.now());

        assertThat(payments.findById(payment.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.succeeded);
        assertThat(invoices.findById(invoice.getId()).orElseThrow().getStatus().name()).isEqualTo("settled");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key = 'payment.succeeded'", Integer.class))
            .isEqualTo(1);
    }

    @Test
    void secondSuccessfulPaymentIsRefundedWithoutRefundingOrder() throws Exception {
        UUID orderId = createAndPayInvoice();
        String firstRef = startFakePayment(orderId, "key-first");
        String secondRef = startFakePayment(orderId, "key-second");

        String firstBody = callbackBody(firstRef, "succeeded", 10000);
        assertThat(postCallback(firstBody, sign(firstBody, FakeProvider.SECRET)).statusCode()).isEqualTo(200);
        String secondBody = callbackBody(secondRef, "succeeded", 10000);
        assertThat(postCallback(secondBody, sign(secondBody, FakeProvider.SECRET)).statusCode()).isEqualTo(200);

        assertThat(refunds.count()).isEqualTo(1);
        var refund = refunds.findAll().get(0);
        assertThat(refund.getReason()).isEqualTo("duplicate_payment");
        assertThat(refund.getStatus()).isEqualTo(RefundStatus.completed);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key = 'payment.succeeded'", Integer.class))
            .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key = 'refund.completed'", Integer.class))
            .isZero();
    }

    @Test
    void unverifiableCallbackIsConfirmedByStatusQuery() throws Exception {
        UUID orderId = UUID.randomUUID();
        var invoice = createInvoice.handleOrderCreated(orderId, UUID.randomUUID(), 10000, "KES", false, null, Instant.now());
        Map<String, Object> requestBody = new HashMap<>();
        requestBody.put("amount_cents", 10000);
        requestBody.put("currency_code", "KES");
        requestBody.put("mode", "lost");
        requestBody.put("callback_url", "http://localhost:1/callback");
        HttpRequest request = HttpRequest.newBuilder(URI.create(FakeProvider.get().baseUrl() + "/v1/payments"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(requestBody)))
            .build();
        HttpResponse<String> providerResponse = client.send(request, HttpResponse.BodyHandlers.ofString());
        String ref = objectMapper.readTree(providerResponse.body()).path("payment_ref").asText();

        Payment payment = Payment.pendingInvoice(invoice.getId(), orderId, "fake", 10000, "KES", null, "session", "test-owner", Instant.now());
        payment.setProviderRef(ref, Instant.now());
        payments.save(payment);

        String body = callbackBody(ref, "succeeded", 10000);
        HttpResponse<String> callback = postCallback(body, "forged-signature");
        assertThat(callback.statusCode()).isEqualTo(200);
        assertThat(payments.findById(payment.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.succeeded);
        assertThat(invoices.findById(invoice.getId()).orElseThrow().getStatus().name()).isEqualTo("settled");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key = 'payment.succeeded'", Integer.class))
            .isEqualTo(1);
    }

    @Test
    void lostCallbackIsRecoveredByReconciliation() throws Exception {
        UUID orderId = UUID.randomUUID();
        var invoice = createInvoice.handleOrderCreated(orderId, UUID.randomUUID(), 10000, "KES", false, null, Instant.now());
        Map<String, Object> requestBody = new HashMap<>();
        requestBody.put("amount_cents", 10000);
        requestBody.put("currency_code", "KES");
        requestBody.put("mode", "lost");
        requestBody.put("callback_url", "http://localhost:1/callback");
        HttpRequest request = HttpRequest.newBuilder(URI.create(FakeProvider.get().baseUrl() + "/v1/payments"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(requestBody)))
            .build();
        HttpResponse<String> providerResponse = client.send(request, HttpResponse.BodyHandlers.ofString());
        String ref = objectMapper.readTree(providerResponse.body()).path("payment_ref").asText();

        Payment payment = Payment.pendingInvoice(invoice.getId(), orderId, "fake", 10000, "KES", null, "session", "test-owner", Instant.now());
        payment.setProviderRef(ref, Instant.now());
        payments.save(payment);

        int recovered = reconcilePayments.reconcilePending(Instant.now().plusSeconds(1));
        assertThat(recovered).isEqualTo(1);
        assertThat(payments.findById(payment.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.succeeded);
        assertThat(invoices.findById(invoice.getId()).orElseThrow().getStatus().name()).isEqualTo("settled");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key = 'payment.succeeded'", Integer.class))
            .isEqualTo(1);
    }

    private UUID createAndPayInvoice() {
        UUID orderId = UUID.randomUUID();
        createInvoice.handleOrderCreated(orderId, UUID.randomUUID(), 10000, "KES", false, null, Instant.now());
        return orderId;
    }

    private String startFakePayment(UUID orderId, String key) throws Exception {
        Map<String, Object> body = new HashMap<>();
        body.put("order_id", orderId.toString());
        body.put("amount_cents", 10000);
        body.put("currency_code", "KES");
        body.put("provider", "fake");
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/billing/payments"))
            .header("Content-Type", "application/json")
            .header("Idempotency-Key", key)
            .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
            .build();
        HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());
        assertThat(response.statusCode()).isEqualTo(202);
        UUID paymentId = UUID.fromString(objectMapper.readTree(response.body()).path("id").asText());
        return payments.findById(paymentId).orElseThrow().getProviderRef();
    }

    private String callbackBody(String ref, String result, long amountCents) throws Exception {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("payment_ref", ref);
        payload.put("result", result);
        payload.put("amount_cents", amountCents);
        payload.put("currency_code", "KES");
        payload.put("occurred_at", "2026-12-31T12:00:00Z");
        return objectMapper.writeValueAsString(payload);
    }

    private HttpResponse<String> postCallback(String body, String signature) throws Exception {
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/billing/callbacks/fake"))
            .header("Content-Type", "application/json")
            .header("X-Fake-Signature", signature)
            .POST(HttpRequest.BodyPublishers.ofString(body))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }

    private String sign(String rawBody, String secret) throws Exception {
        JsonNode node = objectMapper.readTree(rawBody);
        Map<String, Object> sorted = new java.util.TreeMap<>();
        sorted.put("amount_cents", node.path("amount_cents").asLong());
        sorted.put("currency_code", node.path("currency_code").asText());
        sorted.put("occurred_at", node.path("occurred_at").asText());
        sorted.put("payment_ref", node.path("payment_ref").asText());
        sorted.put("result", node.path("result").asText());
        String canonical = objectMapper.writeValueAsString(sorted);
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(canonical.getBytes(StandardCharsets.UTF_8)));
    }
}
