package ticketing.billing.app;

import jakarta.validation.constraints.NotNull;
import java.util.UUID;

public record RefundRequest(@NotNull UUID order_id, String reason) {}
