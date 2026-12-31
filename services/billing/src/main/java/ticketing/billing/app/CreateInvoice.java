package ticketing.billing.app;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.messaging.OutboxWriter;
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Invoice;
import ticketing.billing.domain.InvoiceStatus;
import ticketing.billing.web.ApiException;
import ticketing.billing.web.MetricsRecorder;
import tools.jackson.databind.ObjectMapper;

@Service
public class CreateInvoice {
    private final InvoiceRepository invoices;
    private final JdbcTemplate jdbc;
    private final OutboxWriter outbox;
    private final BillingProperties properties;
    private final MetricsRecorder metrics;
    private final ObjectMapper objectMapper;

    public CreateInvoice(
        InvoiceRepository invoices,
        JdbcTemplate jdbc,
        OutboxWriter outbox,
        BillingProperties properties,
        MetricsRecorder metrics,
        ObjectMapper objectMapper
    ) {
        this.invoices = invoices;
        this.jdbc = jdbc;
        this.outbox = outbox;
        this.properties = properties;
        this.metrics = metrics;
        this.objectMapper = objectMapper;
    }

    @Transactional
    public Invoice handleOrderCreated(
        UUID orderId, UUID eventId, long totalCents, String currencyCode, boolean free, String requestId, Instant now
    ) {
        Invoice existing = invoices.findByOrderId(orderId).orElse(null);
        if (existing != null) {
            return existing;
        }
        if (totalCents < 0) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_amount", "amount must not be negative");
        }
        if (currencyCode == null || currencyCode.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_currency", "currency is required");
        }
        if (!free && totalCents < properties.getMinTicketPriceCents()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.amount_below_minimum", "paid amount is below minimum");
        }
        boolean settled = free || totalCents == 0;
        Map<String, Object> snapshot = new LinkedHashMap<>();
        snapshot.put("order_id", orderId.toString());
        snapshot.put("event_id", eventId.toString());
        snapshot.put("total_cents", totalCents);
        snapshot.put("currency_code", currencyCode);
        snapshot.put("is_free", free);

        Long number = jdbc.queryForObject("SELECT nextval('billing.invoice_number_seq')", Long.class);
        Invoice invoice = Invoice.create(
            String.format("INV-%06d", number),
            orderId,
            eventId,
            totalCents,
            currencyCode,
            free,
            settled ? InvoiceStatus.settled : InvoiceStatus.open,
            "invoice_v1",
            objectMapper.writeValueAsString(snapshot),
            now
        );
        invoices.save(invoice);
        metrics.incrementDomain("invoice", settled ? "settled" : "created");
        if (settled) {
            Map<String, Object> data = new LinkedHashMap<>();
            data.put("invoice_id", invoice.getId().toString());
            data.put("order_id", orderId.toString());
            data.put("is_free", free);
            outbox.write("invoice.settled", orderId.toString(), data, requestId, now);
        }
        return invoice;
    }
}
