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
import java.time.Instant;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import ticketing.billing.app.CreateInvoice;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "billing.outbox-poll-ms=3600000",
        "billing.consumer-enabled=false",
        "billing.reconcile-delay=3600000",
        "billing.auth-jwt-hmac-secret=01234567890123456789012345678901",
        "billing.fake-provider-webhook-secret=test-secret",
        "billing.callback-url=http://localhost:1/api/v1/billing/callbacks/fake"
    }
)
class PaymentOwnershipIntegrationTests {
    private static final String AUTH_SECRET = "01234567890123456789012345678901";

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
    void paymentOwnerAndAdminCanReadPaymentWhileOtherCallerGetsForbidden() throws Exception {
        UUID ownerId = UUID.randomUUID();
        String ownerToken = token("session", ownerId.toString(), false);
        String otherToken = token("session", UUID.randomUUID().toString(), false);
        String adminToken = token("session", UUID.randomUUID().toString(), true);

        UUID paymentId = createInvoicePayment(ownerToken);
        assertThat(jdbc.queryForObject(
            "SELECT owner_kind FROM payments WHERE id = ?", String.class, paymentId
        )).isEqualTo("session");
        assertThat(jdbc.queryForObject(
            "SELECT owner_subject FROM payments WHERE id = ?", String.class, paymentId
        )).isEqualTo(ownerId.toString());

        HttpResponse<String> owner = get("/api/v1/billing/payments/" + paymentId, ownerToken);
        assertThat(owner.statusCode()).isEqualTo(200);
        assertThat(owner.body()).contains(paymentId.toString());

        assertThat(get("/api/v1/billing/payments/" + paymentId, otherToken).statusCode()).isEqualTo(403);
        assertThat(get("/api/v1/billing/payments/" + paymentId, adminToken).statusCode()).isEqualTo(200);
        assertThat(get("/api/v1/billing/payments/" + UUID.randomUUID(), ownerToken).statusCode()).isEqualTo(404);
        assertThat(get("/api/v1/billing/payments/" + paymentId, null).statusCode()).isEqualTo(401);
    }

    @Test
    void guestPaymentRecordsCanonicalPhoneAsOwnerSubject() throws Exception {
        String phone = "+254712345678";
        String guestToken = token("guest", phone, false);
        String otherGuestToken = token("guest", "+254700000000", false);

        UUID paymentId = createInvoicePayment(guestToken);
        assertThat(jdbc.queryForObject(
            "SELECT owner_kind FROM payments WHERE id = ?", String.class, paymentId
        )).isEqualTo("guest");
        assertThat(jdbc.queryForObject(
            "SELECT owner_subject FROM payments WHERE id = ?", String.class, paymentId
        )).isEqualTo(phone);

        assertThat(get("/api/v1/billing/payments/" + paymentId, guestToken).statusCode()).isEqualTo(200);
        assertThat(get("/api/v1/billing/payments/" + paymentId, otherGuestToken).statusCode()).isEqualTo(403);
    }

    @Test
    void depositPaymentRecordsSessionUserAsOwnerSubject() throws Exception {
        UUID ownerId = UUID.randomUUID();
        String ownerToken = token("session", ownerId.toString(), false);
        String otherToken = token("session", UUID.randomUUID().toString(), false);
        Map<String, Object> body = new HashMap<>();
        body.put("event_id", UUID.randomUUID().toString());
        body.put("org_id", UUID.randomUUID().toString());
        body.put("expected_gross_cents", 1_000_000);
        body.put("amount_cents", 200_000);
        body.put("currency_code", "KES");
        body.put("provider", "fake");

        HttpResponse<String> created = post(
            "/api/v1/billing/deposits", body, UUID.randomUUID().toString(), ownerToken
        );
        assertThat(created.statusCode()).isEqualTo(202);
        UUID depositId = UUID.fromString(objectMapperValue(created.body(), "id"));
        UUID paymentId = jdbc.queryForObject(
            "SELECT id FROM payments WHERE deposit_id = ?", UUID.class, depositId
        );
        assertThat(jdbc.queryForObject(
            "SELECT owner_kind FROM payments WHERE id = ?", String.class, paymentId
        )).isEqualTo("session");
        assertThat(jdbc.queryForObject(
            "SELECT owner_subject FROM payments WHERE id = ?", String.class, paymentId
        )).isEqualTo(ownerId.toString());

        assertThat(get("/api/v1/billing/payments/" + paymentId, ownerToken).statusCode()).isEqualTo(200);
        assertThat(get("/api/v1/billing/payments/" + paymentId, otherToken).statusCode()).isEqualTo(403);
    }

    private UUID createInvoicePayment(String token) throws Exception {
        UUID orderId = UUID.randomUUID();
        createInvoice.handleOrderCreated(orderId, UUID.randomUUID(), 10000, "KES", false, null, Instant.now());
        Map<String, Object> body = new HashMap<>();
        body.put("order_id", orderId.toString());
        body.put("amount_cents", 10000);
        body.put("currency_code", "KES");
        body.put("provider", "fake");
        HttpResponse<String> response = post(
            "/api/v1/billing/payments", body, UUID.randomUUID().toString(), token
        );
        assertThat(response.statusCode()).isEqualTo(202);
        return UUID.fromString(objectMapperValue(response.body(), "id"));
    }

    private String objectMapperValue(String json, String field) throws Exception {
        return objectMapper.readTree(json).path(field).asText();
    }

    private String token(String kind, String subject, boolean admin) throws Exception {
        JWTClaimsSet.Builder claims = new JWTClaimsSet.Builder()
            .issuer("nafapass-identity")
            .subject(subject)
            .issueTime(new Date())
            .expirationTime(Date.from(Instant.now().plusSeconds(600)))
            .claim("kind", kind);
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
}
