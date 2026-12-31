package ticketing.billing.app;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.DepositRepository;
import ticketing.billing.adapter.persistence.PayoutRepository;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Deposit;
import ticketing.billing.domain.DepositState;
import ticketing.billing.domain.Payout;
import ticketing.billing.domain.PayoutStatus;
import ticketing.billing.web.ApiException;
import ticketing.billing.web.MetricsRecorder;

@Service
public class SettlePayout {
    private static final String CURRENCY = "KES";

    private final PayoutRepository payouts;
    private final DepositRepository deposits;
    private final JdbcTemplate jdbc;
    private final IdempotencyGuard idempotency;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;
    private final tools.jackson.databind.ObjectMapper objectMapper;

    public SettlePayout(
        PayoutRepository payouts,
        DepositRepository deposits,
        JdbcTemplate jdbc,
        IdempotencyGuard idempotency,
        BillingProperties properties,
        MetricsRecorder metrics,
        tools.jackson.databind.ObjectMapper objectMapper
    ) {
        this.payouts = payouts;
        this.deposits = deposits;
        this.jdbc = jdbc;
        this.idempotency = idempotency;
        this.properties = properties;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Payout handleEventCompleted(UUID eventId, String requestId, Instant now) {
        if (isCancelled(eventId)) {
            return null;
        }
        Payout existing = payouts.findByEventId(eventId).orElse(null);
        if (existing != null) {
            return existing;
        }
        Deposit deposit = deposits.findByEventId(eventId).orElse(null);
        if (deposit == null) {
            return null;
        }
        Amounts amounts = computeAmounts(eventId, deposit);
        Payout payout = Payout.pendingApproval(
            eventId, deposit.getOrgId(), amounts.gross(), amounts.refunds(), amounts.fee(),
            amounts.deposit(), amounts.net(), CURRENCY, now
        );
        payouts.save(payout);
        metrics.incrementDomain("payout", "created");
        return payout;
    }

    @Transactional
    public PayoutResponse approve(UUID payoutId, AuthPrincipal principal, String idempotencyKey, Instant now) {
        if (principal == null || !principal.isAdmin()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "billing.forbidden", "admin role required");
        }
        String endpoint = "POST /api/v1/billing/payouts/" + payoutId + "/approve";
        Optional<String> cached = idempotency.claim(
            idempotencyKey, endpoint, Map.of("payout_id", payoutId.toString()), java.time.Duration.ofHours(24)
        );
        if (cached.isPresent()) {
            return readPayout(cached.get());
        }
        Payout payout = payouts.findByIdForUpdate(payoutId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "billing.payout_not_found", "payout not found"));
        if (payout.getStatus() == PayoutStatus.approved || payout.getStatus() == PayoutStatus.paid) {
            PayoutResponse response = PayoutResponse.from(payout);
            idempotency.store(idempotencyKey, 202, response);
            return response;
        }
        if (payout.getStatus() == PayoutStatus.cancelled) {
            throw new ApiException(HttpStatus.CONFLICT, "billing.payout_cancelled", "payout was cancelled");
        }
        Integer open = jdbc.queryForObject(
            """
            SELECT count(*) FROM refunds
            WHERE event_id = ? AND reason <> 'duplicate_payment' AND status IN ('pending', 'failed', 'needs_admin')
            """,
            Integer.class,
            payout.getEventId()
        );
        if (open != null && open > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "billing.refunds_open", "refunds are still open");
        }
        Deposit deposit = deposits.findByEventIdForUpdate(payout.getEventId())
            .orElseThrow(() -> new ApiException(HttpStatus.CONFLICT, "billing.deposit_missing", "deposit missing"));
        Amounts amounts = computeAmounts(payout.getEventId(), deposit);
        payout.updateAmounts(
            amounts.gross(), amounts.refunds(), amounts.fee(), amounts.deposit(), amounts.net(), now
        );
        payout.approve(principal.userId(), now);
        if (deposit.getState() == DepositState.held) {
            deposit.markReturned(now);
            deposits.save(deposit);
        }
        payouts.save(payout);
        PayoutResponse response = PayoutResponse.from(payout);
        idempotency.store(idempotencyKey, 202, response);
        metrics.incrementDomain("payout", "approved");
        return response;
    }

    private Amounts computeAmounts(UUID eventId, Deposit deposit) {
        long gross = value(jdbc.queryForObject(
            "SELECT coalesce(sum(total_cents), 0) FROM invoices WHERE event_id = ? AND status = 'settled' AND is_free = false",
            Long.class,
            eventId
        ));
        long refunds = value(jdbc.queryForObject(
            "SELECT coalesce(sum(amount_cents), 0) FROM refunds WHERE event_id = ? AND reason <> 'duplicate_payment' AND status = 'completed'",
            Long.class,
            eventId
        ));
        long netSales = Math.max(0, gross - refunds);
        long fee = (netSales * properties.getPlatformFeeBps()) / 10_000;
        long depositCents = deposit.getState() == DepositState.held ? deposit.getAmountCents() : 0;
        long net = gross - refunds - fee + depositCents;
        return new Amounts(gross, refunds, fee, depositCents, net);
    }

    private boolean isCancelled(UUID eventId) {
        Integer count = jdbc.queryForObject(
            "SELECT count(*) FROM cancelled_events WHERE event_id = ?", Integer.class, eventId
        );
        return count != null && count > 0;
    }

    private static long value(Long value) {
        return value == null ? 0 : value;
    }

    private PayoutResponse readPayout(String json) {
        try {
            return objectMapper.readValue(json, PayoutResponse.class);
        } catch (Exception e) {
            throw new IllegalStateException("cached payout response invalid", e);
        }
    }

    private record Amounts(long gross, long refunds, long fee, long deposit, long net) {}
}
