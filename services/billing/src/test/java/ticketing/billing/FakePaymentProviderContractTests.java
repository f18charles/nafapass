package ticketing.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import ticketing.billing.adapter.provider.FakePaymentProvider;
import ticketing.billing.adapter.provider.ProviderException;
import ticketing.billing.config.BillingProperties;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

class FakePaymentProviderContractTests {
    private final HttpClient http = HttpClient.newHttpClient();
    private final ObjectMapper objectMapper = new ObjectMapper();

    @Test
    void initiateQueryRefundAndSignatureVerificationMatchFakeProvider() throws Exception {
        BillingProperties properties = new BillingProperties();
        properties.setFakeProviderBaseUrl(FakeProvider.get().baseUrl());
        properties.setFakeProviderWebhookSecret(FakeProvider.SECRET);
        properties.setProviderTimeout(Duration.ofSeconds(2));
        FakePaymentProvider provider = new FakePaymentProvider(properties, objectMapper);
        int before = paymentCount();

        String clientReference = "client-" + UUID.randomUUID();
        var payment = provider.initiatePayment(
            10000, "KES", null, "http://localhost:1/callback", clientReference
        );
        assertThat(payment.providerRef()).isEqualTo(clientReference);
        var duplicate = provider.initiatePayment(
            10000, "KES", null, "http://localhost:1/callback", clientReference
        );
        assertThat(duplicate.providerRef()).isEqualTo(clientReference);
        assertThat(paymentCount()).isEqualTo(before + 1);
        var status = provider.queryPayment(clientReference);
        assertThat(status.amountCents()).isEqualTo(10000);
        assertThat(status.currencyCode()).isEqualTo("KES");

        var refund = provider.refund(payment.providerRef(), 10000);
        assertThat(refund.status()).isEqualTo("completed");
        assertThat(refund.providerRef()).isNotBlank();

        String raw = "{\"payment_ref\":\"ref-1\",\"result\":\"succeeded\",\"amount_cents\":10000,"
            + "\"currency_code\":\"KES\",\"occurred_at\":\"2026-01-01T00:00:00Z\"}";
        String canonical = "{\"amount_cents\":10000,\"currency_code\":\"KES\","
            + "\"occurred_at\":\"2026-01-01T00:00:00Z\",\"payment_ref\":\"ref-1\",\"result\":\"succeeded\"}";
        String signature = hmac(canonical, FakeProvider.SECRET);
        assertThat(provider.verifyCallback(raw, signature)).isTrue();
        assertThat(provider.verifyCallback(raw, "00" + signature.substring(2))).isFalse();
    }

    @Test
    void slowProviderResponseStillLeavesAcceptedPaymentQueryableByClientReference() throws Exception {
        String baseUrl = FakeProvider.get().baseUrl();
        postConfig(baseUrl, "{\"default_slow_response_ms\":500}");
        try {
            BillingProperties properties = new BillingProperties();
            properties.setFakeProviderBaseUrl(baseUrl);
            properties.setProviderTimeout(Duration.ofMillis(100));
            FakePaymentProvider provider = new FakePaymentProvider(properties, objectMapper);
            String clientReference = "slow-" + UUID.randomUUID();

            assertThatThrownBy(() -> provider.initiatePayment(
                10000, "KES", null, "http://localhost:1/callback", clientReference
            ))
                .isInstanceOf(ProviderException.class);

            properties.setProviderTimeout(Duration.ofSeconds(2));
            var status = provider.queryPayment(clientReference);
            assertThat(status.providerRef()).isEqualTo(clientReference);
            assertThat(status.amountCents()).isEqualTo(10000);
            assertThat(status.currencyCode()).isEqualTo("KES");
        } finally {
            postConfig(baseUrl, "{\"default_slow_response_ms\":0}");
        }
    }

    private int paymentCount() throws Exception {
        HttpResponse<String> response = http.send(
            HttpRequest.newBuilder(URI.create(FakeProvider.get().baseUrl() + "/v1/payments"))
                .timeout(Duration.ofSeconds(2))
                .GET()
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        JsonNode payments = objectMapper.readTree(response.body()).path("payments");
        return payments.size();
    }

    private void postConfig(String baseUrl, String body) throws Exception {
        HttpResponse<String> response = http.send(
            HttpRequest.newBuilder(URI.create(baseUrl + "/v1/config"))
                .timeout(Duration.ofSeconds(2))
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(body))
                .build(),
            HttpResponse.BodyHandlers.ofString()
        );
        assertThat(response.statusCode()).isEqualTo(200);
    }

    private static String hmac(String payload, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }
}
