package ticketing.billing.web;

import jakarta.validation.Valid;
import java.time.Instant;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.app.PaymentResponse;
import ticketing.billing.app.StartPayment;
import ticketing.billing.app.StartPaymentRequest;

@RestController
@RequestMapping("/api/v1/billing/payments")
public class PaymentController {
    private final StartPayment startPayment;

    public PaymentController(StartPayment startPayment) {
        this.startPayment = startPayment;
    }

    @PostMapping
    public ResponseEntity<PaymentResponse> startPayment(
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @Valid @RequestBody StartPaymentRequest request
    ) {
        PaymentResponse response = startPayment.start(request, idempotencyKey, Instant.now());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }
}
