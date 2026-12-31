package ticketing.billing.adapter.provider;

public record ProviderPayment(String providerRef, String status, long amountCents, String currencyCode) {}
