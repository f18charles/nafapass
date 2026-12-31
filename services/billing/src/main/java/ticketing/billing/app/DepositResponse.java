package ticketing.billing.app;

import java.util.UUID;
import ticketing.billing.domain.Deposit;

public record DepositResponse(
    UUID id,
    UUID event_id,
    UUID org_id,
    String state,
    long expected_gross_cents,
    long amount_cents,
    long returned_cents,
    long shortfall_cents
) {
    public static DepositResponse from(Deposit deposit) {
        return new DepositResponse(
            deposit.getId(),
            deposit.getEventId(),
            deposit.getOrgId(),
            deposit.getState().name(),
            deposit.getExpectedGrossCents(),
            deposit.getAmountCents(),
            deposit.getReturnedCents(),
            deposit.getShortfallCents()
        );
    }
}
