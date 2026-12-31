package ticketing.billing.web;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.app.AuthPrincipal;
import ticketing.billing.app.InvoiceLinkSigner;
import ticketing.billing.app.RenderInvoice;

@RestController
@RequestMapping("/api/v1/billing/invoices")
public class InvoiceController {
    private final RenderInvoice renderInvoice;
    private final InvoiceLinkSigner signer;

    public InvoiceController(RenderInvoice renderInvoice, InvoiceLinkSigner signer) {
        this.renderInvoice = renderInvoice;
        this.signer = signer;
    }

    @GetMapping(value = "/{invoice_id}", produces = MediaType.TEXT_HTML_VALUE)
    public ResponseEntity<String> getInvoice(
        @PathVariable("invoice_id") UUID invoiceId,
        @RequestParam(value = "token", required = false) String token,
        @AuthenticationPrincipal AuthPrincipal principal
    ) {
        boolean admin = principal != null && principal.isAdmin();
        if (!admin && !signer.verify(invoiceId, token)) {
            if (principal != null) {
                throw new ApiException(HttpStatus.FORBIDDEN, "billing.forbidden", "invoice access denied");
            }
            throw new ApiException(
                HttpStatus.UNAUTHORIZED,
                "billing.invoice_link_required",
                "valid signed invoice link or admin session required"
            );
        }
        return ResponseEntity.ok().contentType(MediaType.TEXT_HTML).body(renderInvoice.render(invoiceId));
    }
}
