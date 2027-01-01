package ticketing.billing;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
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
import ticketing.billing.adapter.persistence.DepositRepository;
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.persistence.PayoutRepository;
import ticketing.billing.adapter.persistence.RefundRepository;
import ticketing.billing.app.CancelEventFunds;
import ticketing.billing.app.CreateInvoice;
import ticketing.billing.app.RefundOrder;
import ticketing.billing.app.SettlePayout;
import ticketing.billing.domain.Deposit;
import ticketing.billing.domain.Payment;
import ticketing.billing.domain.PaymentStatus;
import ticketing.billing.domain.PayoutStatus;
import ticketing.billing.domain.RefundStatus;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "billing.outbox-poll-ms=3600000",
        "billing.consumer-enabled=false",
        "billing.reconcile-delay=3600000",
        "billing.refund-retry-poll-ms=3600000",
        "billing.reconcile-min-age=PT0S",
        "billing.auth-jwt-hmac-secret=01234567890123456789012345678901",
        "billing.invoice-link-hmac-secret=invoice-link-test-secret",
        "billing.fake-provider-webhook-secret=test-secret",
        "billing.callback-url=http://localhost:1/api/v1/billing/callbacks/fake"
    }
)
class RefundsDepositsPayoutsIntegrationTests {
    private static final String AUTH_SECRET = "01234567890123456789012345678901";

    @DynamicPropertySource
    static void fakeProvider(DynamicPropertyRegistry registry) {
        registry.add("billing.fake-provider-base-url", () -> FakeProvider.get().baseUrl());
    }

    @LocalServerPort
    int port;

    @Autowired JdbcTemplate jdbc;
    @Autowired CreateInvoice createInvoice;
    @Autowired CancelEventFunds cancelEventFunds;
    @Autowired SettlePayout settlePayout;
    @Autowired RefundOrder refundOrder;
    @Autowired InvoiceRepository invoices;
    @Autowired PaymentRepository payments;
    @Autowired RefundRepository refunds;
    @Autowired DepositRepository deposits;
    @Autowired PayoutRepository payouts;
    @Autowired ObjectMapper objectMapper;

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
    void parallelRefundRequestsNeverExceedAmountPaid() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = succeededOrder(eventId, "fake");
        String adminToken = token(true);
        int threads = 8;
        ExecutorService pool = Executors.newFixedThreadPool(threads);
        CountDownLatch ready = new CountDownLatch(threads);
        CountDownLatch go = new CountDownLatch(1);
        List<Future<Integer>> futures = new ArrayList<>();
        for (int i = 0; i < threads; i++) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                go.await();
                Map<String, Object> body = Map.of("order_id", orderId.toString(), "reason", "admin");
                return post("/api/v1/billing/refunds", body, UUID.randomUUID().toString(), adminToken).statusCode();
            }));
        }
        ready.await();
        go.countDown();
        int created = 0;
        int conflicts = 0;
        for (Future<Integer> f : futures) {
            int status = f.get();
            if (status == 201) created++;
            if (status == 409) conflicts++;
        }
        pool.shutdownNow();

        assertThat(created).isEqualTo(1);
        assertThat(conflicts).isEqualTo(threads - 1);
        assertThat(refunds.count()).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT coalesce(sum(amount_cents),0) FROM refunds WHERE order_id = ?", Long.class, orderId))
            .isLessThanOrEqualTo(10000L);
    }

    @Test
    void failedRefundRetriesThenLandsInAdminQueue() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = succeededOrder(eventId, "card");
        String adminToken = token(true);
        Map<String, Object> body = Map.of("order_id", orderId.toString(), "reason", "admin");
        HttpResponse<String> response = post("/api/v1/billing/refunds", body, UUID.randomUUID().toString(), adminToken);
        assertThat(response.statusCode()).isEqualTo(201);
        UUID refundId = UUID.fromString(objectMapper.readTree(response.body()).path("id").asText());
        assertThat(refunds.findById(refundId).orElseThrow().getStatus()).isEqualTo(RefundStatus.failed);

        Instant future = Instant.now().plusSeconds(7200);
        refundOrder.processRetries(future);
        assertThat(refunds.findById(refundId).orElseThrow().getStatus()).isEqualTo(RefundStatus.failed);
        refundOrder.processRetries(future.plusSeconds(7200));
        assertThat(refunds.findById(refundId).orElseThrow().getStatus()).isEqualTo(RefundStatus.needs_admin);

        assertThat(get("/api/v1/billing/refunds/admin", adminToken).statusCode()).isEqualTo(200);
        assertThat(get("/api/v1/billing/refunds/admin", adminToken).body()).contains(refundId.toString());
        assertThat(get("/api/v1/billing/refunds/admin", token(false)).statusCode()).isEqualTo(403);
        assertThat(get("/api/v1/billing/refunds/admin", null).statusCode()).isEqualTo(401);
    }

    @Test
    void cancellationTwiceRefundsOnceCancelsPayoutAndSettlesDeposit() {
        UUID eventId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        heldDeposit(eventId, orgId, 600_000);
        succeededOrder(eventId, "fake");
        assertThat(settlePayout.handleEventCompleted(eventId, null, Instant.now())).isNotNull();
        assertThat(payouts.findByEventId(eventId).orElseThrow().getStatus()).isEqualTo(PayoutStatus.pending_approval);

        assertThat(cancelEventFunds.handleEventCancelled(eventId, "cancelled", null, Instant.now())).isTrue();
        assertThat(cancelEventFunds.handleEventCancelled(eventId, "cancelled", null, Instant.now())).isTrue();

        assertThat(refunds.count()).isEqualTo(1);
        assertThat(refunds.findAll().get(0).getStatus()).isEqualTo(RefundStatus.completed);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key = 'refund.completed'", Integer.class))
            .isEqualTo(1);
        assertThat(payouts.findByEventId(eventId).orElseThrow().getStatus()).isEqualTo(PayoutStatus.cancelled);
        Deposit deposit = deposits.findByEventId(eventId).orElseThrow();
        assertThat(deposit.getReturnedCents()).isEqualTo(100_000);
        assertThat(deposit.getShortfallCents()).isZero();
    }

    @Test
    void payoutApprovalRequiresAdminAndBlocksCancellationAfterwards() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        heldDeposit(eventId, orgId, 600_000);
        succeededOrder(eventId, "fake");
        assertThat(settlePayout.handleEventCompleted(eventId, null, Instant.now())).isNotNull();
        UUID payoutId = payouts.findByEventId(eventId).orElseThrow().getId();

        String approvePath = "/api/v1/billing/payouts/" + payoutId + "/approve";
        assertThat(post(approvePath, Map.of(), UUID.randomUUID().toString(), token(false)).statusCode()).isEqualTo(403);
        HttpResponse<String> approved = post(approvePath, Map.of(), UUID.randomUUID().toString(), token(true));
        assertThat(approved.statusCode()).isEqualTo(202);
        JsonNode body = objectMapper.readTree(approved.body());
        assertThat(body.path("status").asText()).isEqualTo("approved");
        assertThat(body.path("gross_cents").asLong()).isEqualTo(10_000);
        assertThat(body.path("fee_cents").asLong()).isEqualTo(1_000);
        assertThat(body.path("deposit_cents").asLong()).isEqualTo(600_000);
        assertThat(body.path("net_cents").asLong()).isEqualTo(609_000);
        assertThat(deposits.findByEventId(eventId).orElseThrow().getState().name()).isEqualTo("returned");

        assertThat(cancelEventFunds.handleEventCancelled(eventId, "cancelled", null, Instant.now())).isFalse();
        assertThat(refunds.count()).isZero();
        assertThat(payouts.findById(payoutId).orElseThrow().getStatus()).isEqualTo(PayoutStatus.approved);
    }

    @Test
    void payoutApprovalIsBlockedWhileRefundIsOpen() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        heldDeposit(eventId, orgId, 600_000);
        UUID orderId = succeededOrder(eventId, "card");
        Map<String, Object> refundBody = Map.of("order_id", orderId.toString(), "reason", "admin");
        assertThat(post("/api/v1/billing/refunds", refundBody, UUID.randomUUID().toString(), token(true)).statusCode())
            .isEqualTo(201);
        assertThat(settlePayout.handleEventCompleted(eventId, null, Instant.now())).isNotNull();
        UUID payoutId = payouts.findByEventId(eventId).orElseThrow().getId();

        HttpResponse<String> response = post(
            "/api/v1/billing/payouts/" + payoutId + "/approve",
            Map.of(),
            UUID.randomUUID().toString(),
            token(true)
        );
        assertThat(response.statusCode()).isEqualTo(409);
        assertThat(objectMapper.readTree(response.body()).path("code").asText()).isEqualTo("billing.refunds_open");
    }

    @Test
    void latePendingPaymentSuccessAfterCancellationIsRefundedAutomatically() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = UUID.randomUUID();
        var invoice = createInvoice.handleOrderCreated(orderId, eventId, 10000, "KES", false, null, Instant.now());
        String ref = "late-" + UUID.randomUUID();
        Payment payment = Payment.pendingInvoice(
            invoice.getId(), orderId, "fake", 10000, "KES", null, "session", "test-owner", Instant.now()
        );
        payment.setProviderRef(ref, Instant.now());
        payments.save(payment);
        assertThat(cancelEventFunds.handleEventCancelled(eventId, "cancelled", null, Instant.now())).isTrue();
        assertThat(refunds.count()).isZero();

        String body = callbackBody(ref, 10000);
        HttpResponse<String> callback = postCallback(body, sign(body, FakeProvider.SECRET));
        assertThat(callback.statusCode()).isEqualTo(200);
        assertThat(payments.findById(payment.getId()).orElseThrow().getStatus()).isEqualTo(PaymentStatus.succeeded);
        assertThat(refunds.count()).isEqualTo(1);
        assertThat(refunds.findAll().get(0).getReason()).isEqualTo("event_cancelled");
        assertThat(refunds.findAll().get(0).getStatus()).isEqualTo(RefundStatus.completed);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key = 'refund.completed'", Integer.class))
            .isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM outbox WHERE routing_key = 'payment.succeeded'", Integer.class))
            .isZero();
    }

    @Test
    void depositLifecycleRpcAndShortfallBlocking() throws Exception {
        UUID orgId = UUID.randomUUID();
        UUID event1 = UUID.randomUUID();
        String sessionToken = token(false);
        Map<String, Object> bad = depositBody(event1, orgId, 1_000_000, 100_000);
        assertThat(post("/api/v1/billing/deposits", bad, UUID.randomUUID().toString(), sessionToken).statusCode())
            .isEqualTo(400);

        Map<String, Object> req1 = depositBody(event1, orgId, 1_000_000, 200_000);
        String key = UUID.randomUUID().toString();
        HttpResponse<String> first = post("/api/v1/billing/deposits", req1, key, sessionToken);
        assertThat(first.statusCode()).isEqualTo(202);
        String depositId = objectMapper.readTree(first.body()).path("id").asText();
        HttpResponse<String> replay = post("/api/v1/billing/deposits", req1, key, sessionToken);
        assertThat(objectMapper.readTree(replay.body()).path("id").asText()).isEqualTo(depositId);

        assertThat(rpc(event1).path("cleared").asBoolean()).isFalse();
        assertThat(rpc(event1).path("state").asText()).isEqualTo("pending");

        Payment depositPayment = payments.findByDepositId(UUID.fromString(depositId)).get(0);
        String body = callbackBody(depositPayment.getProviderRef(), 200_000);
        assertThat(postCallback(body, sign(body, FakeProvider.SECRET)).statusCode()).isEqualTo(200);
        assertThat(rpc(event1).path("cleared").asBoolean()).isTrue();
        assertThat(rpc(event1).path("state").asText()).isEqualTo("held");

        assertThat(cancelEventFunds.handleEventCancelled(event1, "cancelled", null, Instant.now())).isTrue();
        assertThat(deposits.findByEventId(event1).orElseThrow().getShortfallCents()).isEqualTo(300_000);

        UUID event2 = UUID.randomUUID();
        Map<String, Object> req2 = depositBody(event2, orgId, 10_000_000, 500_000);
        HttpResponse<String> second = post("/api/v1/billing/deposits", req2, UUID.randomUUID().toString(), sessionToken);
        assertThat(second.statusCode()).isEqualTo(202);
        UUID dep2 = UUID.fromString(objectMapper.readTree(second.body()).path("id").asText());
        Payment pay2 = payments.findByDepositId(dep2).get(0);
        String body2 = callbackBody(pay2.getProviderRef(), 500_000);
        assertThat(postCallback(body2, sign(body2, FakeProvider.SECRET)).statusCode()).isEqualTo(200);
        var rpc2 = rpc(event2);
        assertThat(rpc2.path("state").asText()).isEqualTo("held");
        assertThat(rpc2.path("cleared").asBoolean()).isFalse();
    }

    @Test
    void depositPaymentRowIsCommittedBeforeProviderInitiation() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        String sessionToken = token(false);
        String baseUrl = FakeProvider.get().baseUrl();
        setSlowResponse(baseUrl, 1000);
        try {
            int before = fakePaymentCount(baseUrl);
            Map<String, Object> body = depositBody(eventId, orgId, 1_000_000, 200_000);
            HttpRequest request = HttpRequest.newBuilder(
                    URI.create("http://localhost:" + port + "/api/v1/billing/deposits")
                )
                .header("Content-Type", "application/json")
                .header("Idempotency-Key", UUID.randomUUID().toString())
                .header("Authorization", "Bearer " + sessionToken)
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
            var future = client.sendAsync(request, HttpResponse.BodyHandlers.ofString());

            waitForProviderPayment(baseUrl, before);
            assertThat(future.isDone()).isFalse();
            Integer count = jdbc.queryForObject(
                "SELECT count(*) FROM payments p JOIN deposits d ON p.deposit_id = d.id WHERE d.event_id = ?",
                Integer.class,
                eventId
            );
            assertThat(count).isEqualTo(1);
            String providerRef = jdbc.queryForObject(
                "SELECT p.provider_ref FROM payments p JOIN deposits d ON p.deposit_id = d.id WHERE d.event_id = ?",
                String.class,
                eventId
            );
            assertThat(providerRef).isNotBlank();
            assertThat(future.get(5, TimeUnit.SECONDS).statusCode()).isEqualTo(202);
        } finally {
            setSlowResponse(baseUrl, 0);
        }
    }

    @Test
    void billingRoutesRequireAuthAndRefundsRequireAdmin() throws Exception {
        UUID eventId = UUID.randomUUID();
        UUID orderId = succeededOrder(eventId, "fake");
        String sessionToken = token(false);

        Map<String, Object> refundBody = Map.of("order_id", orderId.toString(), "reason", "admin");
        assertThat(post("/api/v1/billing/refunds", refundBody, UUID.randomUUID().toString(), null).statusCode())
            .isEqualTo(401);
        assertThat(post("/api/v1/billing/refunds", refundBody, UUID.randomUUID().toString(), sessionToken).statusCode())
            .isEqualTo(403);
        assertThat(post("/api/v1/billing/refunds", refundBody, UUID.randomUUID().toString(), token(true)).statusCode())
            .isEqualTo(201);

        Map<String, Object> paymentBody = Map.of(
            "order_id", UUID.randomUUID().toString(),
            "amount_cents", 10000,
            "currency_code", "KES",
            "provider", "fake"
        );
        assertThat(post("/api/v1/billing/payments", paymentBody, UUID.randomUUID().toString(), null).statusCode())
            .isEqualTo(401);
        assertThat(post("/api/v1/billing/payments", paymentBody, UUID.randomUUID().toString(), sessionToken).statusCode())
            .isEqualTo(404);

        Map<String, Object> depositRequest = depositBody(UUID.randomUUID(), UUID.randomUUID(), 1_000_000, 200_000);
        assertThat(post("/api/v1/billing/deposits", depositRequest, UUID.randomUUID().toString(), null).statusCode())
            .isEqualTo(401);
        assertThat(post("/api/v1/billing/deposits", depositRequest, UUID.randomUUID().toString(), sessionToken).statusCode())
            .isEqualTo(202);
        assertThat(get("/api/v1/billing/deposits?event_id=" + depositRequest.get("event_id"), null).statusCode())
            .isEqualTo(401);
        assertThat(get("/api/v1/billing/deposits?event_id=" + depositRequest.get("event_id"), sessionToken).statusCode())
            .isEqualTo(200);
    }

    @Test
    void invoiceRequiresSignedLinkOrAdmin() throws Exception {
        var invoice = createInvoice.handleOrderCreated(
            UUID.randomUUID(), UUID.randomUUID(), 10000, "KES", false, null, Instant.now()
        );
        String path = "/api/v1/billing/invoices/" + invoice.getId();
        assertThat(get(path, null).statusCode()).isEqualTo(401);
        assertThat(get(path + "?token=bad", null).statusCode()).isEqualTo(401);
        assertThat(get(path, token(false)).statusCode()).isEqualTo(403);
        assertThat(get(path, token(true)).statusCode()).isEqualTo(200);
        assertThat(get(path + "?token=" + invoiceLinkToken(invoice.getId()), null).statusCode()).isEqualTo(200);
    }

    private String invoiceLinkToken(UUID invoiceId) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(
            "invoice-link-test-secret".getBytes(StandardCharsets.UTF_8),
            "HmacSHA256"
        ));
        return HexFormat.of().formatHex(mac.doFinal(invoiceId.toString().getBytes(StandardCharsets.UTF_8)));
    }

    private UUID succeededOrder(UUID eventId, String provider) {
        UUID orderId = UUID.randomUUID();
        var invoice = createInvoice.handleOrderCreated(orderId, eventId, 10000, "KES", false, null, Instant.now());
        Payment payment = Payment.pendingInvoice(
            invoice.getId(), orderId, provider, 10000, "KES", null, "session", "test-owner", Instant.now()
        );
        payment.setProviderRef("ref-" + UUID.randomUUID(), Instant.now());
        payment.markSucceeded(Instant.now());
        payments.save(payment);
        invoice.markSettled(Instant.now());
        invoices.save(invoice);
        return orderId;
    }

    private void heldDeposit(UUID eventId, UUID orgId, long amount) {
        Deposit deposit = Deposit.due(eventId, orgId, 10_000_000, amount, "KES", Instant.now());
        deposit.markHeld(Instant.now());
        deposits.save(deposit);
    }

    private Map<String, Object> depositBody(UUID eventId, UUID orgId, long expectedGross, long amount) {
        Map<String, Object> body = new HashMap<>();
        body.put("event_id", eventId.toString());
        body.put("org_id", orgId.toString());
        body.put("expected_gross_cents", expectedGross);
        body.put("amount_cents", amount);
        body.put("currency_code", "KES");
        body.put("provider", "fake");
        return body;
    }

    private JsonNode rpc(UUID eventId) throws Exception {
        HttpResponse<String> response = post(
            "/internal/rpc/check-deposit-cleared",
            Map.of("event_id", eventId.toString(), "request_id", UUID.randomUUID().toString()),
            null,
            null
        );
        assertThat(response.statusCode()).isEqualTo(200);
        return objectMapper.readTree(response.body());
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

    private String token(boolean admin) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
            .issuer("nafapass-identity")
            .subject(UUID.randomUUID().toString())
            .issueTime(new Date())
            .expirationTime(Date.from(Instant.now().plusSeconds(600)))
            .claim("kind", "session");
        if (admin) {
            claims.claim("admin", true);
        }
        SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims.build());
        jwt.sign(new MACSigner(AUTH_SECRET.getBytes(StandardCharsets.UTF_8)));
        return jwt.serialize();
    }

    private HttpResponse<String> post(String path, Object body, String idempotencyKey, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        if (idempotencyKey != null) {
            builder.header("Idempotency-Key", idempotencyKey);
        }
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private String callbackBody(String ref, long amount) throws Exception {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("payment_ref", ref);
        payload.put("result", "succeeded");
        payload.put("amount_cents", amount);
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
