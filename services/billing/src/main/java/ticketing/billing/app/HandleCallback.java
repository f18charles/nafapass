package ticketing.billing.app;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.messaging.OutboxWriter;
import ticketing.billing.adapter.persistence.DepositRepository;
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.adapter.provider.ProviderPayment;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Deposit;
import ticketing.billing.domain.Invoice;
import ticketing.billing.domain.Payment;
import ticketing.billing.domain.PaymentStatus;
import ticketing.billing.web.ApiException;
import ticketing.billing.web.MetricsRecorder;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@Service
public class HandleCallback {
    private static final Logger log = LoggerFactory.getLogger(HandleCallback.class);

    private final PaymentRepository payments;
    private final InvoiceRepository invoices;
    private final DepositRepository deposits;
    private final RefundOrder refundOrder;
    private final PaymentProviderRegistry providers;
    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;
    private final ObjectMapper objectMapper;

    public HandleCallback(
        PaymentRepository payments,
        InvoiceRepository invoices,
        DepositRepository deposits,
        RefundOrder refundOrder,
        PaymentProviderRegistry providers,
        JdbcTemplate jdbc,
        OutboxWriter outbox,
        BillingProperties properties,
        MetricsRecorder metrics,
        ObjectMapper objectMapper
    ) {
        this.payments = payments;
        this.invoices = invoices;
        this.deposits = deposits;
        this.refundOrder = refundOrder;
        this.providers = providers;
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.properties = properties;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public void handle(String providerName, String rawBody, String signature, Instant now) {
        CallbackPayload payload = parse(rawBody);
        PaymentProvider provider = providers.find(providerName);
        if (provider == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_provider", "unsupported payment provider");
        }
        boolean valid = provider.verifyCallback(rawBody, signature);
        if (!valid) {
            boolean confirmed = false;
            try {
                ProviderPayment status = provider.queryPayment(payload.paymentRef());
                confirmed = "succeeded".equalsIgnoreCase(status.status())
                    && status.amountCents() == payload.amountCents()
                    && status.currencyCode().equals(payload.currencyCode())
                    && "succeeded".equalsIgnoreCase(payload.result());
            } catch (RuntimeException e) {
                log.warn("callback verification query failed provider={}", providerName);
            }
            if (!confirmed) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "billing.callback_unverified", "callback could not be verified");
            }
        }
        recordCallback(providerName, payload, valid, now);
        applyPayload(providerName, payload, now);
    }

    @Transactional
    public void matchEarlyCallbacks(String providerName, String providerRef, Instant now) {
        List<Map<String, Object>> rows = jdbc.queryForList(
            """
            SELECT payment_ref, result, amount_cents, currency_code, occurred_at
            FROM callbacks
            WHERE provider = ? AND payment_ref = ? AND processed_at IS NULL
            ORDER BY occurred_at ASC
            """,
            providerName,
            providerRef
        );
        for (Map<String, Object> row : rows) {
            CallbackPayload payload = new CallbackPayload(
                String.valueOf(row.get("payment_ref")),
                String.valueOf(row.get("result")),
                ((Number) row.get("amount_cents")).longValue(),
                String.valueOf(row.get("currency_code")),
                ((Timestamp) row.get("occurred_at")).toInstant()
            );
            applyPayload(providerName, payload, now);
        }
    }

    @Transactional
    public void applyQueriedStatus(String providerName, ProviderPayment status, Instant now) {
        Payment payment = payments.findByProviderRef(status.providerRef()).orElse(null);
        if (payment == null) {
            return;
        }
        if ("succeeded".equalsIgnoreCase(status.status())
            && status.amountCents() == payment.getAmountCents()
            && status.currencyCode().equals(payment.getCurrencyCode())) {
            applySuccess(payment, providerName, now);
        } else if ("failed".equalsIgnoreCase(status.status()) && payment.getStatus() == PaymentStatus.pending) {
            payment.markFailed(now);
            payments.save(payment);
            if (payment.getDepositId() != null) {
                deposits.findById(payment.getDepositId()).ifPresent(deposit -> {
                    deposit.markDue(now);
                    deposits.save(deposit);
                });
            }
        }
    }

    private void applyPayload(String providerName, CallbackPayload payload, Instant now) {
        Payment payment = payments.findByProviderRef(payload.paymentRef()).orElse(null);
        if (payment == null) {
            updateCallback(providerName, payload, "pending_match", null);
            return;
        }
        if (payload.amountCents() != payment.getAmountCents()
            || !payload.currencyCode().equals(payment.getCurrencyCode())) {
            updateCallback(providerName, payload, "wrong_amount", now);
            metrics.incrementDomain("callback", "rejected");
            return;
        }
        if ("failed".equalsIgnoreCase(payload.result())) {
            if (payment.getStatus() == PaymentStatus.pending) {
                payment.markFailed(now);
                payments.save(payment);
                if (payment.getDepositId() != null) {
                    deposits.findById(payment.getDepositId()).ifPresent(deposit -> {
                        deposit.markDue(now);
                        deposits.save(deposit);
                    });
                }
            }
            updateCallback(providerName, payload, "failed", now);
            return;
        }
        if (!"succeeded".equalsIgnoreCase(payload.result())) {
            updateCallback(providerName, payload, "ignored", now);
            return;
        }
        String outcome = applySuccess(payment, providerName, now);
        updateCallback(providerName, payload, outcome, now);
    }

    private String applySuccess(Payment payment, String providerName, Instant now) {
        if (payment.getStatus() == PaymentStatus.succeeded) {
            return "duplicate_callback";
        }
        boolean duplicate = false;
        if (payment.getInvoiceId() != null) {
            duplicate = payments.findByInvoiceIdAndStatus(payment.getInvoiceId(), PaymentStatus.succeeded)
                .stream().anyMatch(other -> !other.getId().equals(payment.getId()));
        } else if (payment.getDepositId() != null) {
            duplicate = payments.findByDepositIdAndStatus(payment.getDepositId(), PaymentStatus.succeeded)
                .stream().anyMatch(other -> !other.getId().equals(payment.getId()));
        }
        payment.markSucceeded(now);
        payments.save(payment);

        if (duplicate) {
            Invoice invoice = payment.getInvoiceId() == null ? null : invoices.findById(payment.getInvoiceId()).orElse(null);
            UUID eventId = invoice != null
                ? invoice.getEventId()
                : deposits.findById(payment.getDepositId()).map(Deposit::getEventId).orElse(null);
            if (eventId != null) {
                refundOrder.createForPayment(payment, "duplicate_payment", payment.getOrderId(), eventId, null, now);
            }
            return "duplicate_payment";
        }
        if (payment.getInvoiceId() != null) {
            Invoice invoice = invoices.findById(payment.getInvoiceId()).orElse(null);
            if (invoice == null) {
                return "invoice_missing";
            }
            if (isCancelled(invoice.getEventId())) {
                refundOrder.createForPayment(payment, "event_cancelled", invoice.getOrderId(), invoice.getEventId(), null, now);
                return "cancelled_refund";
            }
            invoice.markSettled(now);
            invoices.save(invoice);
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("payment_id", payment.getId().toString());
            data.put("order_id", payment.getOrderId().toString());
            data.put("amount_cents", payment.getAmountCents());
            data.put("provider", providerName);
            outbox.write("payment.succeeded", payment.getId().toString(), data, null, now);
            metrics.incrementDomain("payment", "succeeded");
            return "applied";
        }
        Deposit deposit = deposits.findById(payment.getDepositId()).orElse(null);
        if (deposit == null) {
            return "deposit_missing";
        }
        deposit.markHeld(now);
        if (isCancelled(deposit.getEventId())) {
            deposit.applyCancellation(0, properties.getCancellationFeeCents(), now);
            deposits.save(deposit);
            return "cancelled_deposit_applied";
        }
        deposits.save(deposit);
        return "applied";
    }

    private boolean isCancelled(UUID eventId) {
        Integer count = jdbc.queryForObject(
            "SELECT count(*) FROM cancelled_events WHERE event_id = ?", Integer.class, eventId
        );
        return count != null && count > 0;
    }

    private void recordCallback(String providerName, CallbackPayload payload, boolean signatureValid, Instant now) {
        jdbc.update(
            """
            INSERT INTO callbacks
              (provider, payment_ref, result, amount_cents, currency_code, occurred_at, received_at, signature_valid)
            VALUES (?, ?, ?, ?, ?, ?, ?, ?)
            ON CONFLICT (provider, payment_ref, result, amount_cents, currency_code, occurred_at)
            DO NOTHING
            """,
            providerName,
            payload.paymentRef(),
            payload.result(),
            payload.amountCents(),
            payload.currencyCode(),
            Timestamp.from(payload.occurredAt()),
            Timestamp.from(now),
            signatureValid
        );
    }

    private void updateCallback(String providerName, CallbackPayload payload, String outcome, Instant processedAt) {
        jdbc.update(
            """
            UPDATE callbacks SET outcome = ?, processed_at = COALESCE(?, processed_at)
            WHERE provider = ? AND payment_ref = ? AND result = ? AND amount_cents = ?
              AND currency_code = ? AND occurred_at = ?
            """,
            outcome,
            processedAt == null ? null : Timestamp.from(processedAt),
            providerName,
            payload.paymentRef(),
            payload.result(),
            payload.amountCents(),
            payload.currencyCode(),
            Timestamp.from(payload.occurredAt())
        );
    }

    private CallbackPayload parse(String rawBody) {
        try {
            JsonNode node = objectMapper.readTree(rawBody);
            return new CallbackPayload(
                node.path("payment_ref").asText(),
                node.path("result").asText(),
                node.path("amount_cents").asLong(),
                node.path("currency_code").asText(),
                Instant.parse(node.path("occurred_at").asText())
            );
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_callback", "invalid callback payload");
        }
    }
}
