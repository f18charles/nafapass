package ticketing.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.charset.StandardCharsets;
import java.util.HexFormat;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.junit.jupiter.api.Test;
import ticketing.billing.adapter.provider.FakePaymentProvider;
import ticketing.billing.config.BillingProperties;
import tools.jackson.databind.ObjectMapper;

class FakePaymentProviderContractTests {
    @Test
    void initiateQueryRefundAndSignatureVerificationMatchFakeProvider() throws Exception {
        BillingProperties properties = new BillingProperties();
        properties.setFakeProviderBaseUrl(FakeProvider.get().baseUrl());
        properties.setFakeProviderWebhookSecret(FakeProvider.SECRET);
        properties.setProviderTimeout(java.time.Duration.ofSeconds(2));
        FakePaymentProvider provider = new FakePaymentProvider(properties, new ObjectMapper());

        var payment = provider.initiatePayment(10000, "KES", null, "http://localhost:1/callback");
        assertThat(payment.providerRef()).isNotBlank();
        var status = provider.queryPayment(payment.providerRef());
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

    private static String hmac(String payload, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(payload.getBytes(StandardCharsets.UTF_8)));
    }
}
