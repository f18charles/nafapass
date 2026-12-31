package ticketing.billing.app;

import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record StartPaymentRequest(
    @NotNull UUID order_id,
    @Min(1) long amount_cents,
    @NotBlank String currency_code,
    @NotBlank String provider,
    String phone
) {}
