package ticketing.billing.app;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Invoice;
import ticketing.billing.domain.InvoiceStatus;
import ticketing.billing.domain.Payment;
import ticketing.billing.web.ApiException;
import tools.jackson.databind.ObjectMapper;

@Service
public class StartPaymentTransaction {
    static final String ENDPOINT = "POST /api/v1/billing/payments";

    private final InvoiceRepository invoices;
    private final PaymentRepository payments;
    private final PaymentProviderRegistry providers;
    private final IdempotencyGuard idempotency;
    private final BillingProperties properties;
    private final ObjectMapper objectMapper;

    public StartPaymentTransaction(
        InvoiceRepository invoices,
        PaymentRepository payments,
        PaymentProviderRegistry providers,
        IdempotencyGuard idempotency,
        BillingProperties properties,
        ObjectMapper objectMapper
    ) {
        this.invoices = invoices;
        this.payments = payments;
        this.providers = providers;
        this.idempotency = idempotency;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public record Prepared(PaymentResponse cached, Payment payment, PaymentProvider provider) {}

    @Transactional
    public Prepared prepare(StartPaymentRequest request, String idempotencyKey, Instant now, AuthPrincipal principal) {
        Optional<String> cached = idempotency.claim(
            idempotencyKey, ENDPOINT, request, Duration.ofHours(24)
        );
        if (cached.isPresent()) {
            return new Prepared(objectMapper.readValue(cached.get(), PaymentResponse.class), null, null);
        }
        if (!"KES".equals(request.currency_code())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_currency", "unsupported currency");
        }
        if (request.amount_cents() < properties.getMinTicketPriceCents()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST, "billing.amount_below_minimum",
                "amount is below minimum paid price"
            );
        }
        PaymentProvider provider = providers.require(request.provider());
        Invoice invoice = invoices.findByOrderId(request.order_id())
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "billing.invoice_not_found", "invoice not found"));
        if (invoice.getStatus() != InvoiceStatus.open) {
            throw new ApiException(
                HttpStatus.CONFLICT, "billing.invoice_already_settled", "invoice is already settled"
            );
        }
        if (invoice.getTotalCents() != request.amount_cents()) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST, "billing.amount_mismatch", "amount does not match invoice"
            );
        }
        Payment payment = Payment.pendingInvoice(
            invoice.getId(),
            invoice.getOrderId(),
            request.provider(),
            request.amount_cents(),
            request.currency_code(),
            request.phone(),
            principal.ownerKind(),
            principal.ownerSubject(),
            now
        );
        payment.setProviderRef(payment.getId().toString(), now);
        payments.save(payment);
        payments.flush();
        return new Prepared(null, payment, provider);
    }

    @Transactional
    public PaymentResponse complete(Payment payment, String idempotencyKey) {
        PaymentResponse response = PaymentResponse.from(payment);
        idempotency.store(idempotencyKey, 202, response);
        return response;
    }

    @Transactional
    public PaymentResponse completeFailed(Payment payment, String idempotencyKey, Instant now) {
        payment.markFailed(now);
        payments.save(payment);
        return complete(payment, idempotencyKey);
    }
}
