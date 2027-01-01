package ticketing.billing.app;

import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.web.ApiException;

@Service
public class GetPayment {
    private final PaymentRepository payments;

    public GetPayment(PaymentRepository payments) {
        this.payments = payments;
    }

    @Transactional(readOnly = true)
    public PaymentResponse get(UUID paymentId) {
        return payments.findById(paymentId)
            .map(PaymentResponse::from)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "billing.payment_not_found", "payment not found"));
    }
}
