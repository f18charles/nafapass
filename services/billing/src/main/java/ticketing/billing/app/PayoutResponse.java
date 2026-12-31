package ticketing.billing.app;

import java.time.Instant;
import java.util.UUID;
import ticketing.billing.domain.Payout;

public record PayoutResponse(
    UUID id,
    UUID event_id,
    UUID org_id,
    long gross_cents,
    long refunds_cents,
    long fee_cents,
    long deposit_cents,
    long net_cents,
    String currency_code,
    String status,
    Instant created_at,
    Instant approved_at
) {
    public static PayoutResponse from(Payout payout) {
        return new PayoutResponse(
            payout.getId(),
            payout.getEventId(),
            payout.getOrgId(),
            payout.getGrossCents(),
            payout.getRefundsCents(),
            payout.getFeeCents(),
            payout.getDepositCents(),
            payout.getNetCents(),
            payout.getCurrencyCode(),
            payout.getStatus().name(),
            payout.getCreatedAt(),
            payout.getApprovedAt()
        );
    }
}
