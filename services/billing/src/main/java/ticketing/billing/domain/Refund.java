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
@Table(name = "refunds", schema = "billing")
public class Refund {
    @Id
    private UUID id;

    @Column(name = "payment_id", nullable = false)
    private UUID paymentId;

    @Column(name = "order_id")
    private UUID orderId;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "amount_cents", nullable = false)
    private long amountCents;

    @Column(name = "currency_code", nullable = false)
    private String currencyCode;

    @Column(nullable = false)
    private String reason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private RefundStatus status;

    @Column(name = "provider_ref")
    private String providerRef;

    @Column(nullable = false)
    private int attempts;

    @Column(name = "next_attempt_at")
    private Instant nextAttemptAt;

    @Column(name = "last_error_code")
    private String lastErrorCode;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    protected Refund() {}

    public static Refund pending(
        UUID paymentId, UUID orderId, UUID eventId, long amountCents, String currencyCode, String reason, Instant now
    ) {
        Refund r = new Refund();
        r.id = UUID.randomUUID();
        r.paymentId = paymentId;
        r.orderId = orderId;
        r.eventId = eventId;
        r.amountCents = amountCents;
        r.currencyCode = currencyCode;
        r.reason = reason;
        r.status = RefundStatus.pending;
        r.attempts = 0;
        r.createdAt = now;
        r.updatedAt = now;
        return r;
    }

    public UUID getId() { return id; }
    public UUID getPaymentId() { return paymentId; }
    public UUID getOrderId() { return orderId; }
    public UUID getEventId() { return eventId; }
    public long getAmountCents() { return amountCents; }
    public String getCurrencyCode() { return currencyCode; }
    public String getReason() { return reason; }
    public RefundStatus getStatus() { return status; }
    public String getProviderRef() { return providerRef; }
    public int getAttempts() { return attempts; }
    public Instant getNextAttemptAt() { return nextAttemptAt; }
    public String getLastErrorCode() { return lastErrorCode; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getCompletedAt() { return completedAt; }

    public void markCompleted(String providerRef, Instant now) {
        this.status = RefundStatus.completed;
        this.providerRef = providerRef;
        this.completedAt = now;
        this.nextAttemptAt = null;
        this.lastErrorCode = null;
        this.updatedAt = now;
    }

    public void markAttemptFailed(String errorCode, Instant nextAttemptAt, boolean exhausted, Instant now) {
        this.attempts += 1;
        this.lastErrorCode = errorCode;
        this.updatedAt = now;
        if (exhausted) {
            this.status = RefundStatus.needs_admin;
            this.nextAttemptAt = null;
        } else {
            this.status = RefundStatus.failed;
            this.nextAttemptAt = nextAttemptAt;
        }
    }

    public void markPendingRetry(Instant now) {
        this.status = RefundStatus.pending;
        this.updatedAt = now;
    }
}
