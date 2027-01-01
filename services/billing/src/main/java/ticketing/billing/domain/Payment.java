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
@Table(name = "payments", schema = "billing")
public class Payment {
    @Id
    private UUID id;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PaymentPurpose purpose;

    @Column(name = "invoice_id")
    private UUID invoiceId;

    @Column(name = "deposit_id")
    private UUID depositId;

    @Column(name = "order_id")
    private UUID orderId;

    @Column(nullable = false)
    private String provider;

    @Column(name = "provider_ref", unique = true)
    private String providerRef;

    @Column(name = "amount_cents", nullable = false)
    private long amountCents;

    @Column(name = "currency_code", nullable = false)
    private String currencyCode;

    private String phone;

    @Column(name = "owner_subject")
    private String ownerSubject;

    @Column(name = "owner_kind")
    private String ownerKind;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private PaymentStatus status;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "succeeded_at")
    private Instant succeededAt;

    protected Payment() {}

    public static Payment pendingInvoice(
        UUID invoiceId, UUID orderId, String provider, long amountCents, String currencyCode, String phone,
        String ownerKind, String ownerSubject, Instant now
    ) {
        Payment p = new Payment();
        p.id = UUID.randomUUID();
        p.purpose = PaymentPurpose.invoice;
        p.invoiceId = invoiceId;
        p.orderId = orderId;
        p.provider = provider;
        p.amountCents = amountCents;
        p.currencyCode = currencyCode;
        p.phone = phone;
        p.ownerKind = ownerKind;
        p.ownerSubject = ownerSubject;
        p.status = PaymentStatus.pending;
        p.createdAt = now;
        p.updatedAt = now;
        return p;
    }

    public static Payment pendingDeposit(
        UUID depositId, String provider, long amountCents, String currencyCode, String phone,
        String ownerKind, String ownerSubject, Instant now
    ) {
        Payment p = new Payment();
        p.id = UUID.randomUUID();
        p.purpose = PaymentPurpose.deposit;
        p.depositId = depositId;
        p.provider = provider;
        p.amountCents = amountCents;
        p.currencyCode = currencyCode;
        p.phone = phone;
        p.ownerKind = ownerKind;
        p.ownerSubject = ownerSubject;
        p.status = PaymentStatus.pending;
        p.createdAt = now;
        p.updatedAt = now;
        return p;
    }

    public UUID getId() { return id; }
    public PaymentPurpose getPurpose() { return purpose; }
    public UUID getInvoiceId() { return invoiceId; }
    public UUID getDepositId() { return depositId; }
    public UUID getOrderId() { return orderId; }
    public String getProvider() { return provider; }
    public String getProviderRef() { return providerRef; }
    public long getAmountCents() { return amountCents; }
    public String getCurrencyCode() { return currencyCode; }
    public String getPhone() { return phone; }
    public String getOwnerSubject() { return ownerSubject; }
    public String getOwnerKind() { return ownerKind; }
    public PaymentStatus getStatus() { return status; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getUpdatedAt() { return updatedAt; }
    public Instant getSucceededAt() { return succeededAt; }

    public void setProviderRef(String providerRef, Instant now) {
        this.providerRef = providerRef;
        this.updatedAt = now;
    }

    public void markSucceeded(Instant now) {
        this.status = PaymentStatus.succeeded;
        this.succeededAt = now;
        this.updatedAt = now;
    }

    public void markFailed(Instant now) {
        this.status = PaymentStatus.failed;
        this.updatedAt = now;
    }
}
