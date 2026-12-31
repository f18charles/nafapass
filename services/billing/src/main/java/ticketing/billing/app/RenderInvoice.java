package ticketing.billing.app;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.util.HtmlUtils;
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.domain.Invoice;
import ticketing.billing.web.ApiException;
import tools.jackson.databind.ObjectMapper;

@Service
public class RenderInvoice {
    private final InvoiceRepository invoices;
    private final ObjectMapper objectMapper;

    public RenderInvoice(InvoiceRepository invoices, ObjectMapper objectMapper) {
        this.invoices = invoices;
        this.objectMapper = objectMapper;
    }

    @Transactional(readOnly = true)
    public String render(UUID invoiceId) {
        Invoice invoice = invoices.findById(invoiceId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "billing.invoice_not_found", "invoice not found"));
        String template = loadTemplate(invoice.getTemplateVersion());
        Map<String, Object> snapshot = objectMapper.readValue(invoice.getSnapshot(), Map.class);
        Map<String, String> values = new LinkedHashMap<>();
        values.put("invoice_number", invoice.getInvoiceNumber());
        values.put("order_id", String.valueOf(snapshot.get("order_id")));
        values.put("event_id", String.valueOf(snapshot.get("event_id")));
        values.put("total_cents", String.valueOf(snapshot.get("total_cents")));
        values.put("currency_code", String.valueOf(snapshot.get("currency_code")));
        values.put("status", invoice.getStatus().name());
        values.put("created_at", invoice.getCreatedAt().toString());
        String html = template;
        for (Map.Entry<String, String> entry : values.entrySet()) {
            html = html.replace("{{" + entry.getKey() + "}}", HtmlUtils.htmlEscape(entry.getValue()));
        }
        return html;
    }

    private String loadTemplate(String version) {
        try {
            ClassPathResource resource = new ClassPathResource("templates/" + version + ".html");
            return new String(resource.getInputStream().readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new ApiException(HttpStatus.NOT_FOUND, "billing.template_not_found", "invoice template not found");
        }
    }
}
