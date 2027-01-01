package ticketing.billing.web;

import jakarta.validation.Valid;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Set;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.adapter.persistence.RefundRepository;
import ticketing.billing.app.AuthPrincipal;
import ticketing.billing.app.RefundOrder;
import ticketing.billing.app.RefundRequest;
import ticketing.billing.app.RefundResponse;
import ticketing.billing.domain.RefundStatus;

@RestController
@RequestMapping("/api/v1/billing/refunds")
public class RefundController {
    private final RefundOrder refundOrder;
    private final RefundRepository refunds;

    public RefundController(RefundOrder refundOrder, RefundRepository refunds) {
        this.refundOrder = refundOrder;
        this.refunds = refunds;
    }

    @PostMapping
    public ResponseEntity<RefundResponse> createRefund(
        @AuthenticationPrincipal AuthPrincipal principal,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @RequestHeader(value = "X-Request-Id", required = false) String requestId,
        @Valid @RequestBody RefundRequest request
    ) {
        if (principal == null || !principal.isAdmin()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "billing.forbidden", "admin role required");
        }
        RefundResponse response = refundOrder.requestRefund(request, idempotencyKey, requestId, Instant.now());
        return ResponseEntity.status(HttpStatus.CREATED).body(response);
    }

    @PostMapping("/{refund_id}/retry")
    public RefundResponse retry(
        @AuthenticationPrincipal AuthPrincipal principal,
        @RequestHeader("Idempotency-Key") String idempotencyKey,
        @RequestHeader(value = "X-Request-Id", required = false) String requestId,
        @PathVariable("refund_id") java.util.UUID refundId
    ) {
        if (principal == null || !principal.isAdmin()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "billing.forbidden", "admin role required");
        }
        return RefundResponse.from(refundOrder.retryAdmin(refundId, requestId, Instant.now()));
    }

    @GetMapping("/admin")
    public List<RefundResponse> adminQueue(
        @AuthenticationPrincipal AuthPrincipal principal,
        @RequestParam(value = "status", required = false) String status
    ) {
        if (principal == null || !principal.isAdmin()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "billing.forbidden", "admin role required");
        }
        Set<RefundStatus> statuses = "failed".equals(status)
            ? EnumSet.of(RefundStatus.failed)
            : "needs_admin".equals(status)
                ? EnumSet.of(RefundStatus.needs_admin)
                : EnumSet.of(RefundStatus.failed, RefundStatus.needs_admin);
        return refunds.findAdminQueue(statuses).stream().map(RefundResponse::from).toList();
    }
}
