package ticketing.billing.adapter.provider;

public interface PaymentProvider {
    String name();
    default boolean configured() { return true; }
    ProviderPayment initiatePayment(
        long amountCents, String currencyCode, String phone, String callbackUrl, String clientReference
    );
    ProviderPayment queryPayment(String providerRef);
    ProviderRefund refund(String paymentRef, long amountCents);
    boolean verifyCallback(String rawBody, String signature);
}
