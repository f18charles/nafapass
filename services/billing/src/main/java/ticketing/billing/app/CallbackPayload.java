package ticketing.billing.app;

import java.time.Instant;

public record CallbackPayload(
    String paymentRef,
    String result,
    long amountCents,
    String currencyCode,
    Instant occurredAt
) {}
