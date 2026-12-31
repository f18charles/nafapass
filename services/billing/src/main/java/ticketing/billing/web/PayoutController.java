package ticketing.billing.web;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.adapter.persistence.PayoutRepository;
import ticketing.billing.app.AuthPrincipal;
import ticketing.billing.app.PayoutResponse;
import ticketing.billing.app.SettlePayout;

@RestController
@RequestMapping("/api/v1/billing/payouts")
public class PayoutController {
    private final PayoutRepository payouts;
    private final SettlePayout settlePayout;

    public PayoutController(PayoutRepository payouts, SettlePayout settlePayout) {
        this.payouts = payouts;
        this.settlePayout = settlePayout;
    }

    @GetMapping
    public List<PayoutResponse> list(
        @AuthenticationPrincipal AuthPrincipal principal,
        @RequestParam(value = "event_id", required = false) UUID eventId
    ) {
        requireAdmin(principal);
        var list = eventId == null ? payouts.findAllByOrderByCreatedAtAsc() : payouts.findByEventIdOrderByCreatedAtAsc(eventId);
        return list.stream().map(PayoutResponse::from).toList();
    }

    @GetMapping("/{payout_id}")
    public PayoutResponse get(
        @AuthenticationPrincipal AuthPrincipal principal,
        @PathVariable("payout_id") UUID payoutId
    ) {
        requireAdmin(principal);
        return payouts.findById(payoutId)
            .map(PayoutResponse::from)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "billing.payout_not_found", "payout not found"));
    }

    @PostMapping("/{payout_id}/approve")
    public ResponseEntity<PayoutResponse> approve(
        @AuthenticationPrincipal AuthPrincipal principal,
        @PathVariable("payout_id") UUID payoutId,
        @RequestHeader("Idempotency-Key") String idempotencyKey
    ) {
        requireAdmin(principal);
        PayoutResponse response = settlePayout.approve(payoutId, principal, idempotencyKey, Instant.now());
        return ResponseEntity.status(HttpStatus.ACCEPTED).body(response);
    }

    private void requireAdmin(AuthPrincipal principal) {
        if (principal == null || !principal.isAdmin()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "billing.forbidden", "admin role required");
        }
    }
}
