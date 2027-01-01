package ticketing.billing.app;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.DepositRepository;
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.adapter.persistence.PayoutRepository;
import ticketing.billing.adapter.persistence.RefundRepository;
import ticketing.billing.domain.Deposit;
import ticketing.billing.domain.DepositState;
import ticketing.billing.domain.Invoice;
import ticketing.billing.domain.InvoiceStatus;
import ticketing.billing.domain.Payout;
import ticketing.billing.domain.Refund;
import ticketing.billing.domain.RefundStatus;
import ticketing.billing.web.ApiException;

@Service
public class EventMoneyService {
    private final DepositRepository deposits;
    private final PayoutRepository payouts;
    private final InvoiceRepository invoices;
    private final RefundRepository refunds;

    public EventMoneyService(
        DepositRepository deposits,
        PayoutRepository payouts,
        InvoiceRepository invoices,
        RefundRepository refunds
    ) {
        this.deposits = deposits;
        this.payouts = payouts;
        this.invoices = invoices;
        this.refunds = refunds;
    }

    @Transactional(readOnly = true)
    public EventMoneyResponse get(UUID eventId, AuthPrincipal principal) {
        if (principal == null || !principal.isSession()) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "billing.unauthenticated", "session required");
        }
        Deposit deposit = deposits.findByEventId(eventId).orElse(null);
        Payout payout = payouts.findByEventId(eventId).orElse(null);
        if (deposit == null && payout == null) {
            throw new ApiException(HttpStatus.NOT_FOUND, "billing.event_money_not_found", "event money not found");
        }
        UUID orgId = payout != null ? payout.getOrgId() : deposit.getOrgId();
        if (!principal.isAdmin() && (principal.orgId() == null || !principal.orgId().equals(orgId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "billing.forbidden", "not a member of this organisation");
        }
        String currency = payout != null ? payout.getCurrencyCode() : deposit.getCurrencyCode();
        long gross = payout != null
            ? payout.getGrossCents()
            : invoices.findByEventId(eventId).stream()
                .filter(invoice -> !invoice.isFree() && invoice.getStatus() == InvoiceStatus.settled)
                .mapToLong(Invoice::getTotalCents)
                .sum();
        long refunded = payout != null
            ? payout.getRefundsCents()
            : refunds.findByEventId(eventId).stream()
                .filter(refund -> refund.getStatus() == RefundStatus.completed)
                .mapToLong(Refund::getAmountCents)
                .sum();
        long fees = payout != null ? payout.getFeeCents() : Math.max(0, gross - refunded) / 10;
        long depositCents = payout != null ? payout.getDepositCents() : deposit.getAmountCents();
        long estimated = payout != null
            ? payout.getNetCents()
            : gross - refunded - fees
                + (deposit.getState() == DepositState.held ? deposit.getAmountCents() : 0);
        return new EventMoneyResponse(
            eventId,
            orgId,
            currency,
            gross,
            refunded,
            fees,
            depositCents,
            estimated,
            deposit == null ? null : DepositResponse.from(deposit),
            payout == null ? null : PayoutResponse.from(payout)
        );
    }
}
