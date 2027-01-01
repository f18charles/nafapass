package ticketing.billing.app;

import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.ProviderException;
import ticketing.billing.adapter.provider.ProviderPayment;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Payment;
import ticketing.billing.web.MetricsRecorder;

@Service
public class StartPayment {
    private static final Logger log = LoggerFactory.getLogger(StartPayment.class);

    private final StartPaymentTransaction transactions;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;
    private final HandleCallback handleCallback;

    public StartPayment(
        StartPaymentTransaction transactions,
        BillingProperties properties,
        MetricsRecorder metrics,
        HandleCallback handleCallback
    ) {
        this.transactions = transactions;
        this.properties = properties;
        this.metrics = metrics;
        this.handleCallback = handleCallback;
    }

    public PaymentResponse start(
        StartPaymentRequest request, String idempotencyKey, Instant now, AuthPrincipal principal
    ) {
        StartPaymentTransaction.Prepared prepared = transactions.prepare(request, idempotencyKey, now, principal);
        if (prepared.cached() != null) {
            return prepared.cached();
        }
        Payment payment = prepared.payment();
        PaymentProvider provider = prepared.provider();
        boolean failed = false;
        try {
            ProviderPayment providerPayment = provider.initiatePayment(
                payment.getAmountCents(),
                payment.getCurrencyCode(),
                payment.getPhone(),
                properties.getCallbackUrl(),
                payment.getProviderRef()
            );
            if (!payment.getProviderRef().equals(providerPayment.providerRef())) {
                throw new ProviderException("provider did not echo client reference");
            }
            if ("failed".equalsIgnoreCase(providerPayment.status())) {
                failed = true;
            } else {
                handleCallback.matchEarlyCallbacks(payment.getProvider(), payment.getProviderRef(), now);
            }
        } catch (RuntimeException e) {
            log.warn("provider initiation did not complete; keeping payment pending payment_id={}", payment.getId());
        }
        PaymentResponse response = failed
            ? transactions.completeFailed(payment, idempotencyKey, now)
            : transactions.complete(payment, idempotencyKey);
        metrics.incrementDomain("payment", "initiated");
        return response;
    }
}
