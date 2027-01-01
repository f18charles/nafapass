package ticketing.billing.adapter.provider;

import org.springframework.stereotype.Component;

@Component
public class MpesaPaymentProvider implements PaymentProvider {
    @Override
    public String name() { return "mpesa"; }

    @Override
    public boolean configured() { return false; }

    @Override
    public ProviderPayment initiatePayment(
        long amountCents, String currencyCode, String phone, String callbackUrl, String clientReference
    ) {
        throw new ProviderException("mpesa provider is not configured");
    }

    @Override
    public ProviderPayment queryPayment(String providerRef) {
        throw new ProviderException("mpesa provider is not configured");
    }

    @Override
    public ProviderRefund refund(String paymentRef, long amountCents) {
        throw new ProviderException("mpesa provider is not configured");
    }

    @Override
    public boolean verifyCallback(String rawBody, String signature) {
        return false;
    }
}
