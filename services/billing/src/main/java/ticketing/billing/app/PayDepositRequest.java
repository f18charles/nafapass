package ticketing.billing.app;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record PayDepositRequest(
    @NotNull UUID event_id,
    @NotNull UUID org_id,
    @Min(0) long expected_gross_cents,
    @Min(1) long amount_cents,
    @NotBlank String currency_code,
    @NotBlank String provider,
    String phone
) {}
