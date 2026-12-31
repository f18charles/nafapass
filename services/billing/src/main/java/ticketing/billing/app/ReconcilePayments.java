package ticketing.billing.app;

import java.time.Instant;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.adapter.provider.ProviderPayment;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Payment;
import ticketing.billing.domain.PaymentStatus;
import ticketing.billing.web.MetricsRecorder;

@Service
public class ReconcilePayments {
    private static final Logger log = LoggerFactory.getLogger(ReconcilePayments.class);

    private final PaymentRepository payments;
    private final PaymentProviderRegistry providers;
    private final HandleCallback handleCallback;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;

    public ReconcilePayments(
        PaymentRepository payments,
        PaymentProviderRegistry providers,
        HandleCallback handleCallback,
        BillingProperties properties,
        MetricsRecorder metrics
    ) {
        this.payments = payments;
        this.providers = providers;
        this.handleCallback = handleCallback;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Scheduled(fixedDelayString = "${billing.reconcile-delay:30000}")
    public void scheduled() {
        reconcilePending(Instant.now());
    }

    @Transactional
    public int reconcilePending(Instant now) {
        Instant cutoff = now.minus(properties.getReconcileMinAge());
        List<Payment> pending = payments.findPendingWithRefOlderThan(PaymentStatus.pending, cutoff);
        int recovered = 0;
        for (Payment payment : pending) {
            PaymentProvider provider = providers.find(payment.getProvider());
            if (provider == null) {
                continue;
            }
            try {
                ProviderPayment status = provider.queryPayment(payment.getProviderRef());
                if ("succeeded".equalsIgnoreCase(status.status())
                    || "failed".equalsIgnoreCase(status.status())) {
                    handleCallback.applyQueriedStatus(payment.getProvider(), status, now);
                    if ("succeeded".equalsIgnoreCase(status.status())) {
                        recovered += 1;
                        metrics.incrementDomain("payment", "reconciled");
                    }
                }
            } catch (RuntimeException e) {
                log.warn("reconciliation query failed payment_id={}", payment.getId());
            }
        }
        return recovered;
    }
}
