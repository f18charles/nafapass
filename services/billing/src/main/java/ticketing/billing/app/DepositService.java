package ticketing.billing.app;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.DepositRepository;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.adapter.provider.ProviderException;
import ticketing.billing.adapter.provider.ProviderPayment;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Deposit;
import ticketing.billing.domain.DepositState;
import ticketing.billing.domain.Payment;
import ticketing.billing.web.ApiException;
import ticketing.billing.web.MetricsRecorder;
import tools.jackson.databind.ObjectMapper;

@Service
public class DepositService {
    private static final Logger log = LoggerFactory.getLogger(DepositService.class);
    private static final String ENDPOINT = "POST /api/v1/billing/deposits";

    private final DepositRepository deposits;
    private final PaymentRepository payments;
    private final PaymentProviderRegistry providers;
    private final IdempotencyGuard idempotency;
    private final HandleCallback handleCallback;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;
    private final ObjectMapper objectMapper;

    public DepositService(
        DepositRepository deposits,
        PaymentRepository payments,
        PaymentProviderRegistry providers,
        IdempotencyGuard idempotency,
        HandleCallback handleCallback,
        BillingProperties properties,
        MetricsRecorder metrics,
        ObjectMapper objectMapper
    ) {
        this.deposits = deposits;
        this.payments = payments;
        this.providers = providers;
        this.idempotency = idempotency;
        this.handleCallback = handleCallback;
        this.properties = properties;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    public long requiredDeposit(long expectedGrossCents) {
        if (expectedGrossCents < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_amount", "expected gross must not be negative");
        }
        long rate = Math.addExact(Math.multiplyExact(expectedGrossCents, properties.getDepositRateBps()), 9_999) / 10_000;
        return Math.max(properties.getDepositMinCents(), rate);
    }

    @Transactional
    public DepositResponse pay(PayDepositRequest request, String idempotencyKey, Instant now) {
        Optional<String> cached = idempotency.claim(idempotencyKey, ENDPOINT, request, Duration.ofHours(24));
        if (cached.isPresent()) {
            return objectMapper.readValue(cached.get(), DepositResponse.class);
        }
        if (!"KES".equals(request.currency_code())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_currency", "unsupported currency");
        }
        PaymentProvider provider = providers.require(request.provider());
        long required = requiredDeposit(request.expected_gross_cents());
        if (request.amount_cents() != required) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.deposit_amount_mismatch", "deposit amount does not match formula");
        }
        Deposit deposit = deposits.findByEventId(request.event_id()).orElse(null);
        if (deposit != null) {
            if (!deposit.getOrgId().equals(request.org_id())
                || deposit.getExpectedGrossCents() != request.expected_gross_cents()
                || deposit.getAmountCents() != request.amount_cents()) {
                throw new ApiException(HttpStatus.CONFLICT, "billing.deposit_exists", "deposit already exists with different details");
            }
            if (deposit.getState() != DepositState.due) {
                DepositResponse response = DepositResponse.from(deposit);
                idempotency.store(idempotencyKey, 202, response);
                return response;
            }
        } else {
            deposit = Deposit.due(
                request.event_id(), request.org_id(), request.expected_gross_cents(),
                request.amount_cents(), request.currency_code(), now
            );
        }
        deposit.markPending(now);
        deposits.save(deposit);
        Payment payment = Payment.pendingDeposit(
            deposit.getId(), provider.name(), deposit.getAmountCents(), deposit.getCurrencyCode(), request.phone(), now
        );
        String clientReference = payment.getId().toString();
        payment.setProviderRef(clientReference, now);
        payments.save(payment);
        try {
            ProviderPayment providerPayment = provider.initiatePayment(
                payment.getAmountCents(), payment.getCurrencyCode(), payment.getPhone(),
                properties.getCallbackUrl(), clientReference
            );
            if (!clientReference.equals(providerPayment.providerRef())) {
                throw new ProviderException("provider did not echo client reference");
            }
            payment.setProviderRef(providerPayment.providerRef(), now);
            payments.save(payment);
            handleCallback.matchEarlyCallbacks(payment.getProvider(), payment.getProviderRef(), now);
        } catch (RuntimeException e) {
            log.warn("deposit provider initiation did not complete; keeping pending deposit_id={}", deposit.getId());
        }
        DepositResponse response = DepositResponse.from(deposit);
        idempotency.store(idempotencyKey, 202, response);
        metrics.incrementDomain("deposit", "initiated");
        return response;
    }

    @Transactional(readOnly = true)
    public DepositResponse get(UUID eventId) {
        Deposit deposit = deposits.findByEventId(eventId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "billing.deposit_not_found", "deposit not found"));
        return DepositResponse.from(deposit);
    }

    @Transactional(readOnly = true)
    public DepositCheckResponse checkCleared(UUID eventId) {
        Deposit deposit = deposits.findByEventId(eventId).orElse(null);
        if (deposit == null) {
            return new DepositCheckResponse(false, "due");
        }
        boolean cleared = deposit.getState() == DepositState.held && !deposits.hasOpenShortfall(deposit.getOrgId());
        return new DepositCheckResponse(cleared, deposit.getState().name());
    }
}
