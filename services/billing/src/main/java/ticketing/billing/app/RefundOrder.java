package ticketing.billing.app;

import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.messaging.OutboxWriter;
import ticketing.billing.adapter.persistence.DepositRepository;
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.persistence.RefundRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.adapter.provider.ProviderRefund;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Payment;
import ticketing.billing.domain.PaymentStatus;
import ticketing.billing.domain.Refund;
import ticketing.billing.domain.RefundStatus;
import ticketing.billing.web.ApiException;
import ticketing.billing.web.MetricsRecorder;

@Service
public class RefundOrder {
    private static final Logger log = LoggerFactory.getLogger(RefundOrder.class);

    private final RefundRepository refunds;
    private final PaymentRepository payments;
    private final InvoiceRepository invoices;
    private final DepositRepository deposits;
    private final PaymentProviderRegistry providers;
    private final OutboxWriter outbox;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;
    private final IdempotencyGuard idempotency;
    private final tools.jackson.databind.ObjectMapper objectMapper;

    public RefundOrder(
        RefundRepository refunds,
        PaymentRepository payments,
        InvoiceRepository invoices,
        DepositRepository deposits,
        PaymentProviderRegistry providers,
        OutboxWriter outbox,
        BillingProperties properties,
        MetricsRecorder metrics,
        IdempotencyGuard idempotency,
        tools.jackson.databind.ObjectMapper objectMapper
    ) {
        this.refunds = refunds;
        this.payments = payments;
        this.invoices = invoices;
        this.deposits = deposits;
        this.providers = providers;
        this.outbox = outbox;
        this.properties = properties;
        this.metrics = metrics;
        this.idempotency = idempotency;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public RefundResponse requestRefund(RefundRequest request, String idempotencyKey, String requestId, Instant now) {
        String endpoint = "POST /api/v1/billing/refunds";
        java.util.Optional<String> cached = idempotency.claim(
            idempotencyKey, endpoint, request, java.time.Duration.ofHours(24)
        );
        if (cached.isPresent()) {
            return objectMapper.readValue(cached.get(), RefundResponse.class);
        }
        String reason = request.reason() == null || request.reason().isBlank() ? "admin" : request.reason();
        if (!java.util.Set.of("event_cancelled", "date_moved", "buyer_change_of_mind", "duplicate_payment", "admin").contains(reason)) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_reason", "unsupported refund reason");
        }
        Refund refund = refundOrder(request.order_id(), reason, requestId, now);
        RefundResponse response = RefundResponse.from(refund);
        idempotency.store(idempotencyKey, 201, response);
        return response;
    }

    @Transactional
    public List<Refund> createOrderRefunds(UUID orderId, String reason, String requestId, Instant now) {
        List<Payment> succeeded = payments.findSucceededByOrderIdForUpdate(orderId, PaymentStatus.succeeded);
        List<Refund> created = new ArrayList<>();
        for (Payment payment : succeeded) {
            if (refunds.findByPaymentIdAndReason(payment.getId(), reason).isPresent()) {
                continue;
            }
            long reserved = refunds.sumReservedByPaymentId(payment.getId());
            long available = payment.getAmountCents() - reserved;
            if (available <= 0) {
                continue;
            }
            UUID eventId = eventIdFor(payment);
            if (eventId == null) {
                continue;
            }
            Refund refund = Refund.pending(
                payment.getId(), payment.getOrderId(), eventId, available,
                payment.getCurrencyCode(), reason, now
            );
            refunds.save(refund);
            attempt(refund, requestId, now);
            created.add(refund);
        }
        return created;
    }

    @Transactional
    public Refund refundOrder(UUID orderId, String reason, String requestId, Instant now) {
        List<Refund> created = createOrderRefunds(orderId, reason, requestId, now);
        if (created.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "billing.already_refunded", "order is already refunded or has no payment");
        }
        return created.get(0);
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
    public Refund retryAdmin(UUID refundId, String requestId, Instant now) {
        Refund refund = refunds.findById(refundId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "billing.refund_not_found", "refund not found"));
        if (refund.getStatus() == RefundStatus.completed) {
            return refund;
        }
        refund.markPendingRetry(now);
        refunds.save(refund);
        return attempt(refund, requestId, now);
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

    @Scheduled(fixedDelayString = "${billing.refund-retry-poll-ms:5000}")
    public void scheduledRetries() {
        processRetries(Instant.now());
    }

    @Transactional
    public int processRetries(Instant now) {
        List<Refund> due = refunds.findDueForRetry(Set.of(RefundStatus.pending, RefundStatus.failed), now);
        int attempted = 0;
        for (Refund refund : due) {
            attempt(refund, null, now);
            attempted += 1;
        }
        return attempted;
    }

    private UUID eventIdFor(Payment payment) {
        if (payment.getInvoiceId() != null) {
            return invoices.findById(payment.getInvoiceId()).map(i -> i.getEventId()).orElse(null);
        }
        if (payment.getDepositId() != null) {
            return deposits.findById(payment.getDepositId()).map(d -> d.getEventId()).orElse(null);
        }
        return null;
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
