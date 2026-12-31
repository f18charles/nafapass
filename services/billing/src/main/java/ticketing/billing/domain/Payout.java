package ticketing.billing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;

@Entity
@Table(name = "payouts", schema = "billing")
public class Payout {
    @Id
    private UUID id;

    @Column(name = "event_id", nullable = false, unique = true)
    private UUID eventId;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "gross_cents", nullable = false)
    private long grossCents;

    @Column(name = "refunds_cents", nullable = false)
    private long refundsCents;

    @Column(name = "fee_cents", nullable = false)
    private long feeCents;

    @Column(name = "deposit_cents", nullable = false)
    private long depositCents;

    @Column(name = "net_cents", nullable = false)
    private long netCents;

    @Column(name = "currency_code", nullable = false)
    private String currencyCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PayoutStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "approved_at")
    private Instant approvedAt;

    @Column(name = "approved_by")
    private UUID approvedBy;

    protected Payout() {}

    public static Payout pendingApproval(
        UUID eventId, UUID orgId, long grossCents, long refundsCents, long feeCents,
        long depositCents, long netCents, String currencyCode, Instant now
    ) {
        Payout p = new Payout();
        p.id = UUID.randomUUID();
        p.eventId = eventId;
        p.orgId = orgId;
        p.grossCents = grossCents;
        p.refundsCents = refundsCents;
        p.feeCents = feeCents;
        p.depositCents = depositCents;
        p.netCents = netCents;
        p.currencyCode = currencyCode;
        p.status = PayoutStatus.pending_approval;
        p.createdAt = now;
        p.updatedAt = now;
        return p;
    }

    public UUID getId() { return id; }
    public UUID getEventId() { return eventId; }
    public UUID getOrgId() { return orgId; }
    public long getGrossCents() { return grossCents; }
    public long getRefundsCents() { return refundsCents; }
    public long getFeeCents() { return feeCents; }
    public long getDepositCents() { return depositCents; }
    public long getNetCents() { return netCents; }
    public String getCurrencyCode() { return currencyCode; }
    public PayoutStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getApprovedAt() { return approvedAt; }
    public UUID getApprovedBy() { return approvedBy; }

    public void updateAmounts(long gross, long refunds, long fee, long deposit, long net, Instant now) {
        this.grossCents = gross;
        this.refundsCents = refunds;
        this.feeCents = fee;
        this.depositCents = deposit;
        this.netCents = net;
        this.updatedAt = now;
    }

    public void approve(UUID adminId, Instant now) {
        this.status = PayoutStatus.approved;
        this.approvedBy = adminId;
        this.approvedAt = now;
        this.updatedAt = now;
    }

    public void cancel(Instant now) {
        if (status == PayoutStatus.pending_approval) {
            this.status = PayoutStatus.cancelled;
            this.updatedAt = now;
        }
    }
}
