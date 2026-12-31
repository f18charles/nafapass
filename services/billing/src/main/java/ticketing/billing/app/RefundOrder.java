package ticketing.billing.app;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.messaging.OutboxWriter;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.persistence.RefundRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.adapter.provider.ProviderRefund;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Payment;
import ticketing.billing.domain.Refund;
import ticketing.billing.domain.RefundStatus;
import ticketing.billing.web.ApiException;
import ticketing.billing.web.MetricsRecorder;

@Service
public class RefundOrder {
    private static final Logger log = LoggerFactory.getLogger(RefundOrder.class);

    private final RefundRepository refunds;
    private final PaymentRepository payments;
    private final PaymentProviderRegistry providers;
    private final OutboxWriter outbox;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;

    public RefundOrder(
        RefundRepository refunds,
        PaymentRepository payments,
        PaymentProviderRegistry providers,
        OutboxWriter outbox,
        BillingProperties properties,
        MetricsRecorder metrics
    ) {
        this.refunds = refunds;
        this.payments = payments;
        this.providers = providers;
        this.outbox = outbox;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Transactional
    public Refund createForPayment(
        Payment payment,
        String reason,
        UUID orderId,
        UUID eventId,
        String requestId,
        Instant now
    ) {
        Refund existing = refunds.findByPaymentIdAndReason(payment.getId(), reason).orElse(null);
        if (existing != null) {
            return existing;
        }
        long reserved = refunds.sumReservedByPaymentId(payment.getId());
        if (reserved + payment.getAmountCents() > payment.getAmountCents()) {
            throw new ApiException(HttpStatus.CONFLICT, "billing.refund_exceeds_paid", "refund exceeds amount paid");
        }
        Refund refund = Refund.pending(
            payment.getId(), orderId, eventId, payment.getAmountCents(),
            payment.getCurrencyCode(), reason, now
        );
        refunds.save(refund);
        attempt(refund, requestId, now);
        return refund;
    }

    @Transactional
    public Refund attempt(Refund refund, String requestId, Instant now) {
        if (refund.getStatus() == RefundStatus.completed || refund.getStatus() == RefundStatus.needs_admin) {
            return refund;
        }
        Payment payment = payments.findById(refund.getPaymentId()).orElse(null);
        if (payment == null) {
            markFailure(refund, "payment_not_found", now);
            refunds.save(refund);
            return refund;
        }
        PaymentProvider provider = providers.find(payment.getProvider());
        if (provider == null) {
            markFailure(refund, "provider_not_found", now);
            refunds.save(refund);
            return refund;
        }
        if (payment.getProviderRef() == null) {
            markFailure(refund, "provider_ref_missing", now);
            refunds.save(refund);
            return refund;
        }
        try {
            ProviderRefund result = provider.refund(payment.getProviderRef(), refund.getAmountCents());
            if ("completed".equalsIgnoreCase(result.status())) {
                refund.markCompleted(result.providerRef(), now);
                refunds.save(refund);
                emitCompleted(refund, requestId, now);
                metrics.incrementDomain("refund", "completed");
            } else {
                markFailure(refund, result.errorCode() == null ? "refund_failed" : result.errorCode(), now);
                refunds.save(refund);
                metrics.incrementDomain("refund", "failed");
            }
        } catch (RuntimeException e) {
            log.warn("refund attempt failed refund_id={}", refund.getId());
            markFailure(refund, "provider_error", now);
            refunds.save(refund);
        }
        return refund;
    }

    private void markFailure(Refund refund, String errorCode, Instant now) {
        int nextAttempt = refund.getAttempts() + 1;
        boolean exhausted = nextAttempt >= properties.getRefundMaxAttempts();
        long multiplier = 1L << Math.min(refund.getAttempts(), 6);
        Instant next = now.plus(properties.getRefundRetryBaseDelay().multipliedBy(multiplier));
        refund.markAttemptFailed(errorCode, next, exhausted, now);
    }

    private void emitCompleted(Refund refund, String requestId, Instant now) {
        if ("duplicate_payment".equals(refund.getReason())) {
            return;
        }
        Map<String, Object> data = new LinkedHashMap<>();
        data.put("refund_id", refund.getId().toString());
        if (refund.getOrderId() != null) {
            data.put("order_id", refund.getOrderId().toString());
        }
        data.put("amount_cents", refund.getAmountCents());
        data.put("currency_code", refund.getCurrencyCode());
        data.put("reason", refund.getReason());
        outbox.write("refund.completed", refund.getId().toString(), data, requestId, now);
    }
}
