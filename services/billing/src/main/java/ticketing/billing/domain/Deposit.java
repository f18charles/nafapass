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
@Table(name = "deposits", schema = "billing")
public class Deposit {
    @Id
    private UUID id;

    @Column(name = "event_id", nullable = false, unique = true)
    private UUID eventId;

    @Column(name = "org_id", nullable = false)
    private UUID orgId;

    @Column(name = "expected_gross_cents", nullable = false)
    private long expectedGrossCents;

    @Column(name = "amount_cents", nullable = false)
    private long amountCents;

    @Column(name = "currency_code", nullable = false)
    private String currencyCode;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private DepositState state;

    @Column(name = "actual_costs_cents", nullable = false)
    private long actualCostsCents;

    @Column(name = "cancellation_fee_cents", nullable = false)
    private long cancellationFeeCents;

    @Column(name = "returned_cents", nullable = false)
    private long returnedCents;

    @Column(name = "shortfall_cents", nullable = false)
    private long shortfallCents;

    @Column(name = "shortfall_paid_at")
    private Instant shortfallPaidAt;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    protected Deposit() {}

    public static Deposit due(
        UUID eventId, UUID orgId, long expectedGrossCents, long amountCents, String currencyCode, Instant now
    ) {
        Deposit d = new Deposit();
        d.id = UUID.randomUUID();
        d.eventId = eventId;
        d.orgId = orgId;
        d.expectedGrossCents = expectedGrossCents;
        d.amountCents = amountCents;
        d.currencyCode = currencyCode;
        d.state = DepositState.due;
        d.createdAt = now;
        d.updatedAt = now;
        return d;
    }

    public UUID getId() { return id; }
    public UUID getEventId() { return eventId; }
    public UUID getOrgId() { return orgId; }
    public long getExpectedGrossCents() { return expectedGrossCents; }
    public long getAmountCents() { return amountCents; }
    public String getCurrencyCode() { return currencyCode; }
    public DepositState getState() { return state; }
    public long getActualCostsCents() { return actualCostsCents; }
    public long getCancellationFeeCents() { return cancellationFeeCents; }
    public long getReturnedCents() { return returnedCents; }
    public long getShortfallCents() { return shortfallCents; }
    public Instant getShortfallPaidAt() { return shortfallPaidAt; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }

    public void markPending(Instant now) {
        if (state == DepositState.due) {
            state = DepositState.pending;
            updatedAt = now;
        }
    }

    public void markHeld(Instant now) {
        state = DepositState.held;
        updatedAt = now;
    }

    public void markDue(Instant now) {
        state = DepositState.due;
        updatedAt = now;
    }

    public void applyCancellation(long actualCosts, long fee, Instant now) {
        if (state == DepositState.returned || state == DepositState.applied) {
            return;
        }
        long totalCosts = Math.addExact(actualCosts, fee);
        this.actualCostsCents = actualCosts;
        this.cancellationFeeCents = fee;
        this.returnedCents = Math.max(0, amountCents - totalCosts);
        this.shortfallCents = Math.max(0, totalCosts - amountCents);
        this.state = returnedCents > 0 ? DepositState.returned : DepositState.applied;
        this.updatedAt = now;
    }

    public void markReturned(Instant now) {
        if (state == DepositState.held) {
            state = DepositState.returned;
            returnedCents = amountCents;
            updatedAt = now;
        }
    }
}
