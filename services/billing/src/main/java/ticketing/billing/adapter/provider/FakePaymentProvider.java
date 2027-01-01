package ticketing.billing.adapter.provider;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Component;
import ticketing.billing.config.BillingProperties;
import tools.jackson.databind.ObjectMapper;

@Component
public class FakePaymentProvider implements PaymentProvider {
    private final BillingProperties properties;
    private final ObjectMapper objectMapper;
    private final HttpClient http;

    public FakePaymentProvider(BillingProperties properties, ObjectMapper objectMapper) {
        this.properties = properties;
        this.objectMapper = objectMapper;
        Duration timeout = properties.getProviderTimeout();
        this.http = HttpClient.newBuilder().connectTimeout(timeout).build();
    }

    @Override
    public String name() { return "fake"; }

    @Override
    public boolean configured() {
        String secret = properties.getFakeProviderWebhookSecret();
        String baseUrl = properties.getFakeProviderBaseUrl();
        return secret != null && !secret.isBlank() && baseUrl != null && !baseUrl.isBlank();
    }

    @Override
    public ProviderPayment initiatePayment(
        long amountCents, String currencyCode, String phone, String callbackUrl, String clientReference
    ) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("amount_cents", amountCents);
        body.put("currency_code", currencyCode);
        body.put("callback_url", callbackUrl);
        if (clientReference != null && !clientReference.isBlank()) {
            body.put("client_reference", clientReference);
        }
        if (phone != null && !phone.isBlank()) {
            body.put("phone", phone);
        }
        Map<String, Object> response = post("/v1/payments", body);
        String ref = String.valueOf(response.get("payment_ref"));
        String status = String.valueOf(response.getOrDefault("status", "pending"));
        return new ProviderPayment(ref, status, amountCents, currencyCode);
    }

    @Override
    public ProviderPayment queryPayment(String providerRef) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + "/v1/payments/" + providerRef + "/status"))
                .timeout(properties.getProviderTimeout())
                .GET()
                .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ProviderException("fake provider status query failed");
            }
            Map<String, Object> body = readMap(response.body());
            return new ProviderPayment(
                String.valueOf(body.get("payment_ref")),
                String.valueOf(body.get("status")),
                ((Number) body.getOrDefault("amount_cents", 0)).longValue(),
                String.valueOf(body.getOrDefault("currency_code", "KES"))
            );
        } catch (ProviderException e) {
            throw e;
        } catch (Exception e) {
            throw new ProviderException("fake provider status query failed", e);
        }
    }

    @Override
    public ProviderRefund refund(String paymentRef, long amountCents) {
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("payment_ref", paymentRef);
        body.put("amount_cents", amountCents);
        Map<String, Object> response = post("/v1/refunds", body);
        Object reason = response.get("reason");
        return new ProviderRefund(
            response.get("refund_ref") == null ? null : String.valueOf(response.get("refund_ref")),
            String.valueOf(response.getOrDefault("status", "failed")),
            reason == null ? null : String.valueOf(reason)
        );
    }

    @Override
    public boolean verifyCallback(String rawBody, String signature) {
        String secret = properties.getFakeProviderWebhookSecret();
        if (secret == null || secret.isBlank() || signature == null || signature.isBlank()) {
            return false;
        }
        try {
            Object parsed = objectMapper.readValue(rawBody, Object.class);
            String canonical = objectMapper.writeValueAsString(CanonicalJson.sorted(parsed));
            String expected = hmac(canonical.getBytes(StandardCharsets.UTF_8), secret);
            return MessageDigest.isEqual(
                expected.getBytes(StandardCharsets.UTF_8),
                signature.toLowerCase().getBytes(StandardCharsets.UTF_8)
            );
        } catch (Exception e) {
            return false;
        }
    }

    private Map<String, Object> post(String path, Map<String, Object> body) {
        try {
            HttpRequest request = HttpRequest.newBuilder(URI.create(baseUrl() + path))
                .timeout(properties.getProviderTimeout())
                .header("Content-Type", "application/json")
                .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)))
                .build();
            HttpResponse<String> response = http.send(request, HttpResponse.BodyHandlers.ofString());
            if (response.statusCode() < 200 || response.statusCode() >= 300) {
                throw new ProviderException("fake provider returned " + response.statusCode());
            }
            return readMap(response.body());
        } catch (ProviderException e) {
            throw e;
        } catch (Exception e) {
            throw new ProviderException("fake provider call failed", e);
        }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> readMap(String json) {
        return objectMapper.readValue(json, Map.class);
    }

    private String baseUrl() {
        return properties.getFakeProviderBaseUrl().replaceAll("/+$", "");
    }

    private static String hmac(byte[] data, String secret) throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        return HexFormat.of().formatHex(mac.doFinal(data));
    }
}
