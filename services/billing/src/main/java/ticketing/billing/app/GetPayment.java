package ticketing.billing.app;

import java.util.Objects;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.domain.Payment;
import ticketing.billing.web.ApiException;

@Service
public class GetPayment {
    private final PaymentRepository payments;

    public GetPayment(PaymentRepository payments) {
        this.payments = payments;
    }

    @Transactional(readOnly = true)
    public PaymentResponse get(UUID paymentId, AuthPrincipal principal) {
        Payment payment = payments.findById(paymentId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "billing.payment_not_found", "payment not found"));
        if (principal == null) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "billing.unauthenticated", "authentication required");
        }
        if (principal.isAdmin()) {
            return PaymentResponse.from(payment);
        }
        boolean owner = Objects.equals(payment.getOwnerKind(), principal.kind())
            && Objects.equals(payment.getOwnerSubject(), principal.subject());
        if (!owner) {
            throw new ApiException(HttpStatus.FORBIDDEN, "billing.forbidden", "payment access denied");
        }
        return PaymentResponse.from(payment);
    }
}
