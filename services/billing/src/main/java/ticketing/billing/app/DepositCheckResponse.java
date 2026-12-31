package ticketing.billing.app;

public record DepositCheckResponse(boolean cleared, String state) {}
