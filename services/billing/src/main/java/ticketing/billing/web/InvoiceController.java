package ticketing.billing.web;

import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.app.RenderInvoice;

@RestController
@RequestMapping("/api/v1/billing/invoices")
public class InvoiceController {
    private final RenderInvoice renderInvoice;

    public InvoiceController(RenderInvoice renderInvoice) {
        this.renderInvoice = renderInvoice;
    }

    @GetMapping(value = "/{invoice_id}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> getInvoice(@PathVariable("invoice_id") UUID invoiceId) {
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(renderInvoice.render(invoiceId));
    }
}
