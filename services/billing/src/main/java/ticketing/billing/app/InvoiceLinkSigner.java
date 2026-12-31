package ticketing.billing.app;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.HexFormat;
import java.util.UUID;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import org.springframework.stereotype.Service;
import ticketing.billing.config.BillingProperties;

@Service
public class InvoiceLinkSigner {
    private final String secret;

    public InvoiceLinkSigner(BillingProperties properties) {
        this.secret = properties.getInvoiceLinkHmacSecret();
    }

    public String sign(UUID invoiceId) {
        if (secret == null || secret.isBlank()) {
            throw new IllegalStateException("invoice link signing secret is not configured");
        }
        return hmac(invoiceId.toString(), secret);
    }

    public boolean verify(UUID invoiceId, String token) {
        if (secret == null || secret.isBlank() || token == null || token.isBlank()) {
            return false;
        }
        String expected = hmac(invoiceId.toString(), secret);
        return MessageDigest.isEqual(
            expected.getBytes(StandardCharsets.UTF_8),
            token.getBytes(StandardCharsets.UTF_8)
        );
    }

    private static String hmac(String value, String secret) {
        try {
            Mac mac = Mac.getInstance("HmacSHA256");
            mac.init(new SecretKeySpec(secret.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
            return HexFormat.of().formatHex(mac.doFinal(value.getBytes(StandardCharsets.UTF_8)));
        } catch (Exception e) {
            throw new IllegalStateException("failed to sign invoice link", e);
        }
    }
}
