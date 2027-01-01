package ticketing.billing.app;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.adapter.provider.ProviderException;
import ticketing.billing.adapter.provider.ProviderPayment;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Invoice;
import ticketing.billing.domain.InvoiceStatus;
import ticketing.billing.domain.Payment;
import ticketing.billing.web.ApiException;
import ticketing.billing.web.MetricsRecorder;
import tools.jackson.databind.ObjectMapper;

@Service
public class StartPayment {
    private static final Logger log = LoggerFactory.getLogger(StartPayment.class);
    private static final String ENDPOINT = "POST /api/v1/billing/payments";

    private final InvoiceRepository invoices;
    private final PaymentRepository payments;
    private final PaymentProviderRegistry providers;
    private final IdempotencyGuard idempotency;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;
    private final ObjectMapper objectMapper;
    private final HandleCallback handleCallback;

    public StartPayment(
        InvoiceRepository invoices,
        PaymentRepository payments,
        PaymentProviderRegistry providers,
        IdempotencyGuard idempotency,
        BillingProperties properties,
        MetricsRecorder metrics,
        ObjectMapper objectMapper,
        HandleCallback handleCallback
    ) {
        this.invoices = invoices;
        this.payments = payments;
        this.providers = providers;
        this.idempotency = idempotency;
        this.properties = properties;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
        this.handleCallback = handleCallback;
    }

    @Transactional
    public PaymentResponse start(StartPaymentRequest request, String idempotencyKey, Instant now) {
        Optional<String> cached = idempotency.claim(idempotencyKey, ENDPOINT, request, Duration.ofHours(24));
        if (cached.isPresent()) {
            return objectMapper.readValue(cached.get(), PaymentResponse.class);
        }
        if (!"KES".equals(request.currency_code())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_currency", "unsupported currency");
        }
        if (request.amount_cents() < properties.getMinTicketPriceCents()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.amount_below_minimum", "amount is below minimum paid price");
        }
        PaymentProvider provider = providers.require(request.provider());
        Invoice invoice = invoices.findByOrderId(request.order_id())
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "billing.invoice_not_found", "invoice not found"));
        if (invoice.getStatus() != InvoiceStatus.open) {
            throw new ApiException(HttpStatus.CONFLICT, "billing.invoice_already_settled", "invoice is already settled");
        }
        if (invoice.getTotalCents() != request.amount_cents()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.amount_mismatch", "amount does not match invoice");
        }
        Payment payment = Payment.pendingInvoice(
            invoice.getId(),
            invoice.getOrderId(),
            request.provider(),
            request.amount_cents(),
            request.currency_code(),
            request.phone(),
            now
        );
        String clientReference = payment.getId().toString();
        payment.setProviderRef(clientReference, now);
        payments.save(payment);

        try {
            ProviderPayment providerPayment = provider.initiatePayment(
                payment.getAmountCents(),
                payment.getCurrencyCode(),
                payment.getPhone(),
                properties.getCallbackUrl(),
                clientReference
            );
            if (!clientReference.equals(providerPayment.providerRef())) {
                throw new ProviderException("provider did not echo client reference");
            }
            payment.setProviderRef(providerPayment.providerRef(), now);
            payments.save(payment);
            handleCallback.matchEarlyCallbacks(payment.getProvider(), payment.getProviderRef(), now);
        } catch (RuntimeException e) {
            log.warn("provider initiation did not complete; keeping payment pending payment_id={}", payment.getId());
        }
        PaymentResponse response = PaymentResponse.from(payment);
        idempotency.store(idempotencyKey, 202, response);
        metrics.incrementDomain("payment", "initiated");
        return response;
    }
}
