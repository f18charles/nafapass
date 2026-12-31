package ticketing.billing.app;

import java.time.Instant;
import java.util.UUID;
import ticketing.billing.domain.Refund;

public record RefundResponse(
    UUID id,
    UUID order_id,
    String status,
    long amount_cents,
    Instant created_at
) {
    public static RefundResponse from(Refund refund) {
        return new RefundResponse(
            refund.getId(),
            refund.getOrderId(),
            refund.getStatus().name(),
            refund.getAmountCents(),
            refund.getCreatedAt()
        );
    }
}
