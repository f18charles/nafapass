package ticketing.billing.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import java.time.Instant;
import java.util.UUID;
import org.hibernate.annotations.ColumnTransformer;

@Entity
@Table(name = "invoices", schema = "billing")
public class Invoice {
    @Id
    private UUID id;

    @Column(name = "invoice_number", nullable = false, unique = true)
    private String invoiceNumber;

    @Column(name = "order_id", nullable = false, unique = true)
    private UUID orderId;

    @Column(name = "event_id", nullable = false)
    private UUID eventId;

    @Column(name = "total_cents", nullable = false)
    private long totalCents;

    @Column(name = "currency_code", nullable = false)
    private String currencyCode;

    @Column(name = "is_free", nullable = false)
    private boolean free;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false)
    private InvoiceStatus status;

    @Column(name = "template_version", nullable = false)
    private String templateVersion;

    @Column(nullable = false, columnDefinition = "jsonb")
    @ColumnTransformer(write = "?::jsonb")
    private String snapshot;

    @Column(name = "created_at", nullable = false)
    private Instant createdAt;

    @Column(name = "settled_at")
    private Instant settledAt;

    protected Invoice() {}

    public static Invoice create(
        String invoiceNumber,
        UUID orderId,
        UUID eventId,
        long totalCents,
        String currencyCode,
        boolean free,
        InvoiceStatus status,
        String templateVersion,
        String snapshot,
        Instant now
    ) {
        Invoice invoice = new Invoice();
        invoice.id = UUID.randomUUID();
        invoice.invoiceNumber = invoiceNumber;
        invoice.orderId = orderId;
        invoice.eventId = eventId;
        invoice.totalCents = totalCents;
        invoice.currencyCode = currencyCode;
        invoice.free = free;
        invoice.status = status;
        invoice.templateVersion = templateVersion;
        invoice.snapshot = snapshot;
        invoice.createdAt = now;
        if (status == InvoiceStatus.settled) {
            invoice.settledAt = now;
        }
        return invoice;
    }

    public void markSettled(Instant now) {
        if (status == InvoiceStatus.open) {
            status = InvoiceStatus.settled;
            settledAt = now;
        }
    }

    public UUID getId() { return id; }
    public String getInvoiceNumber() { return invoiceNumber; }
    public UUID getOrderId() { return orderId; }
    public UUID getEventId() { return eventId; }
    public long getTotalCents() { return totalCents; }
    public String getCurrencyCode() { return currencyCode; }
    public boolean isFree() { return free; }
    public InvoiceStatus getStatus() { return status; }
    public String getTemplateVersion() { return templateVersion; }
    public String getSnapshot() { return snapshot; }
    public Instant getCreatedAt() { return createdAt; }
    public Instant getSettledAt() { return settledAt; }
}
