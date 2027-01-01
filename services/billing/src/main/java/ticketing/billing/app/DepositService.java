package ticketing.billing.app;

import java.time.Instant;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.DepositRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.ProviderException;
import ticketing.billing.adapter.provider.ProviderPayment;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Deposit;
import ticketing.billing.domain.DepositState;
import ticketing.billing.domain.Payment;
import ticketing.billing.web.ApiException;
import ticketing.billing.web.MetricsRecorder;

@Service
public class DepositService {
    private static final Logger log = LoggerFactory.getLogger(DepositService.class);

    private final DepositTransaction transactions;
    private final DepositRepository deposits;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;
    private final HandleCallback handleCallback;

    public DepositService(
        DepositTransaction transactions,
        DepositRepository deposits,
        BillingProperties properties,
        MetricsRecorder metrics,
        HandleCallback handleCallback
    ) {
        this.transactions = transactions;
        this.deposits = deposits;
        this.properties = properties;
        this.metrics = metrics;
        this.handleCallback = handleCallback;
    }

    static long requiredDeposit(BillingProperties properties, long expectedGrossCents) {
        if (expectedGrossCents < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_amount", "expected gross must not be negative");
        }
        long rate = Math.addExact(Math.multiplyExact(expectedGrossCents, properties.getDepositRateBps()), 9_999) / 10_000;
        return Math.max(properties.getDepositMinCents(), rate);
    }

    public long requiredDeposit(long expectedGrossCents) {
        return requiredDeposit(properties, expectedGrossCents);
    }

    public DepositResponse pay(
        PayDepositRequest request, String idempotencyKey, Instant now, AuthPrincipal principal
    ) {
        DepositTransaction.Prepared prepared = transactions.prepare(request, idempotencyKey, now, principal);
        if (prepared.cached() != null) {
            return prepared.cached();
        }
        Deposit deposit = prepared.deposit();
        Payment payment = prepared.payment();
        PaymentProvider provider = prepared.provider();
        try {
            ProviderPayment providerPayment = provider.initiatePayment(
                payment.getAmountCents(), payment.getCurrencyCode(), payment.getPhone(),
                properties.getCallbackUrl(), payment.getProviderRef()
            );
            if (!payment.getProviderRef().equals(providerPayment.providerRef())) {
                throw new ProviderException("provider did not echo client reference");
            }
            handleCallback.matchEarlyCallbacks(payment.getProvider(), payment.getProviderRef(), now);
        } catch (RuntimeException e) {
            log.warn("deposit provider initiation did not complete; keeping pending deposit_id={}", deposit.getId());
        }
        DepositResponse response = transactions.complete(deposit, idempotencyKey);
        metrics.incrementDomain("deposit", "initiated");
        return response;
    }

    @Transactional(readOnly = true)
    public DepositResponse get(java.util.UUID eventId) {
        Deposit deposit = deposits.findByEventId(eventId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "billing.deposit_not_found", "deposit not found"));
        return DepositResponse.from(deposit);
    }

    @Transactional(readOnly = true)
    public DepositCheckResponse checkCleared(java.util.UUID eventId) {
        Deposit deposit = deposits.findByEventId(eventId).orElse(null);
        if (deposit == null) {
            return new DepositCheckResponse(false, "due");
        }
        boolean cleared = deposit.getState() == DepositState.held && !deposits.hasOpenShortfall(deposit.getOrgId());
        return new DepositCheckResponse(cleared, deposit.getState().name());
    }
}
