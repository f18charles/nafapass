package ticketing.billing.app;

import java.time.Duration;
import java.time.Instant;
import java.util.Optional;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.DepositRepository;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Deposit;
import ticketing.billing.domain.DepositState;
import ticketing.billing.domain.Payment;
import ticketing.billing.web.ApiException;
import tools.jackson.databind.ObjectMapper;

@Service
public class DepositTransaction {
    static final String ENDPOINT = "POST /api/v1/billing/deposits";

    private final DepositRepository deposits;
    private final PaymentRepository payments;
    private final PaymentProviderRegistry providers;
    private final IdempotencyGuard idempotency;
    private final BillingProperties properties;
    private final ObjectMapper objectMapper;

    public DepositTransaction(
        DepositRepository deposits,
        PaymentRepository payments,
        PaymentProviderRegistry providers,
        IdempotencyGuard idempotency,
        BillingProperties properties,
        ObjectMapper objectMapper
    ) {
        this.deposits = deposits;
        this.payments = payments;
        this.providers = providers;
        this.idempotency = idempotency;
        this.properties = properties;
        this.objectMapper = objectMapper;
    }

    public record Prepared(
        DepositResponse cached, Deposit deposit, Payment payment, PaymentProvider provider
    ) {}

    @Transactional
    public Prepared prepare(PayDepositRequest request, String idempotencyKey, Instant now, AuthPrincipal principal) {
        Optional<String> cached = idempotency.claim(
            idempotencyKey, ENDPOINT, request, Duration.ofHours(24)
        );
        if (cached.isPresent()) {
            return new Prepared(
                objectMapper.readValue(cached.get(), DepositResponse.class), null, null, null
            );
        }
        if (!"KES".equals(request.currency_code())) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_currency", "unsupported currency");
        }
        PaymentProvider provider = providers.require(request.provider());
        long required = DepositService.requiredDeposit(properties, request.expected_gross_cents());
        if (request.amount_cents() != required) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST, "billing.deposit_amount_mismatch",
                "deposit amount does not match formula"
            );
        }
        Deposit deposit = deposits.findByEventId(request.event_id()).orElse(null);
        if (deposit != null) {
            if (!deposit.getOrgId().equals(request.org_id())
                || deposit.getExpectedGrossCents() != request.expected_gross_cents()
                || deposit.getAmountCents() != request.amount_cents()) {
                throw new ApiException(
                    HttpStatus.CONFLICT, "billing.deposit_exists",
                    "deposit already exists with different details"
                );
            }
            if (deposit.getState() != DepositState.due) {
                DepositResponse response = DepositResponse.from(deposit);
                idempotency.store(idempotencyKey, 202, response);
                return new Prepared(response, null, null, null);
            }
        } else {
            deposit = Deposit.due(
                request.event_id(), request.org_id(), request.expected_gross_cents(),
                request.amount_cents(), request.currency_code(), now
            );
        }
        deposit.markPending(now);
        deposits.save(deposit);
        deposits.flush();
        Payment payment = Payment.pendingDeposit(
            deposit.getId(), provider.name(), deposit.getAmountCents(),
            deposit.getCurrencyCode(), request.phone(),
            principal.ownerKind(), principal.ownerSubject(), now
        );
        payment.setProviderRef(payment.getId().toString(), now);
        payments.save(payment);
        payments.flush();
        return new Prepared(null, deposit, payment, provider);
    }

    @Transactional
    public DepositResponse complete(Deposit deposit, String idempotencyKey) {
        DepositResponse response = DepositResponse.from(deposit);
        idempotency.store(idempotencyKey, 202, response);
        return response;
    }
}
