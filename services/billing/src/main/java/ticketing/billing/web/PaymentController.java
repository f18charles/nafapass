package ticketing.billing.web;

import jakarta.validation.Valid;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.app.AuthPrincipal;
import ticketing.billing.app.GetPayment;
import ticketing.billing.app.PaymentResponse;
import ticketing.billing.app.StartPayment;
import ticketing.billing.app.StartPaymentRequest;

@RestController
@RequestMapping("/api/v1/billing/payments")
public class PaymentController {
    private final StartPayment startPayment;
    private final GetPayment getPayment;

    public PaymentController(StartPayment startPayment, GetPayment getPayment) {
        this.startPayment = startPayment;
        this.getPayment = getPayment;
    }

    @PostMapping
    public ResponseEntity<PaymentResponse> startPayment(
        @AuthenticationPrincipal AuthPrincipal principal,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @Valid @RequestBody StartPaymentRequest request
    ) {
        PaymentResponse response = startPayment.start(request, idempotencyKey, Instant.now(), principal);
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    @GetMapping("/{payment_id}")
    public PaymentResponse getPayment(
        @AuthenticationPrincipal AuthPrincipal principal,
        @PathVariable("payment_id") UUID paymentId
    ) {
        return getPayment.get(paymentId, principal);
    }
}
