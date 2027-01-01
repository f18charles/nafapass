package ticketing.billing.app;

import java.util.UUID;

public record EventMoneyResponse(
    UUID event_id,
    UUID org_id,
    String currency_code,
    long gross_cents,
    long refunds_cents,
    long fees_cents,
    long deposit_cents,
    long estimated_payout_cents,
    DepositResponse deposit,
    PayoutResponse payout
) {}
