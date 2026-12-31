package ticketing.billing.app;

import java.time.Instant;
import java.util.UUID;
import ticketing.billing.domain.Payment;

public record PaymentResponse(UUID id, String status, long amount_cents, String currency_code, Instant created_at) {
    public static PaymentResponse from(Payment payment) {
        return new PaymentResponse(
            payment.getId(),
            payment.getStatus().name(),
            payment.getAmountCents(),
            payment.getCurrencyCode(),
            payment.getCreatedAt()
        );
    }
}
