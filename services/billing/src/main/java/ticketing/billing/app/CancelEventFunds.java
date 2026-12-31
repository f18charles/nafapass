package ticketing.billing.app;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.DepositRepository;
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.adapter.persistence.PayoutRepository;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Deposit;
import ticketing.billing.domain.Invoice;
import ticketing.billing.domain.Payout;
import ticketing.billing.domain.PayoutStatus;
import ticketing.billing.web.MetricsRecorder;

@Service
public class CancelEventFunds {
    private static final Logger log = LoggerFactory.getLogger(CancelEventFunds.class);

    private final InvoiceRepository invoices;
    private final DepositRepository deposits;
    private final PayoutRepository payouts;
    private final RefundOrder refundOrder;
    private final JdbcTemplate jdbc;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;

    public CancelEventFunds(
        InvoiceRepository invoices,
        DepositRepository deposits,
        PayoutRepository payouts,
        RefundOrder refundOrder,
        JdbcTemplate jdbc,
        BillingProperties properties,
        MetricsRecorder metrics
    ) {
        this.invoices = invoices;
        this.deposits = deposits;
        this.payouts = payouts;
        this.refundOrder = refundOrder;
        this.jdbc = jdbc;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Transactional
    public boolean handleEventCancelled(UUID eventId, String reason, String requestId, Instant now) {
        Payout payout = payouts.findByEventId(eventId).orElse(null);
        if (payout != null && (payout.getStatus() == PayoutStatus.approved || payout.getStatus() == PayoutStatus.paid)) {
            log.warn("event cancellation blocked because payout already occurred event_id={}", eventId);
            return false;
        }
        if (payout != null && payout.getStatus() == PayoutStatus.pending_approval) {
            payout.cancel(now);
            payouts.save(payout);
        }
        jdbc.update(
            """
            INSERT INTO cancelled_events (event_id, reason, cancelled_at) VALUES (?, ?, ?)
            ON CONFLICT (event_id) DO UPDATE SET reason = EXCLUDED.reason, cancelled_at = EXCLUDED.cancelled_at
            """,
            eventId,
            reason == null ? "event_cancelled" : reason,
            Timestamp.from(now)
        );
        List<Invoice> eventInvoices = invoices.findByEventId(eventId);
        for (Invoice invoice : eventInvoices) {
            refundOrder.createOrderRefunds(invoice.getOrderId(), "event_cancelled", requestId, now);
        }
        deposits.findByEventIdForUpdate(eventId).ifPresent(deposit -> {
            if (deposit.getState() == ticketing.billing.domain.DepositState.held) {
                deposit.applyCancellation(0, properties.getCancellationFeeCents(), now);
                deposits.save(deposit);
            }
        });
        metrics.incrementDomain("event", "cancelled_settlement");
        return true;
    }

    @Transactional
    public void handleOrderRejected(UUID orderId, String reason, String requestId, Instant now) {
        String refundReason = "event_cancelled".equals(reason) ? "event_cancelled" : "admin";
        refundOrder.createOrderRefunds(orderId, refundReason, requestId, now);
    }
}
