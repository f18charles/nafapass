package ticketing.billing.web;

import jakarta.validation.Valid;
import java.time.Instant;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.app.DepositResponse;
import ticketing.billing.app.DepositService;
import ticketing.billing.app.PayDepositRequest;

@RestController
@RequestMapping("/api/v1/billing/deposits")
public class DepositController {
    private final DepositService deposits;

    public DepositController(DepositService deposits) {
        this.deposits = deposits;
    }

    @PostMapping
    public ResponseEntity<DepositResponse> pay(
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @Valid @RequestBody PayDepositRequest request
    ) {
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(deposits.pay(request, idempotencyKey, Instant.now()));
    }

    @GetMapping
    public DepositResponse get(@RequestParam("event_id") UUID eventId) {
        return deposits.get(eventId);
    }
}
