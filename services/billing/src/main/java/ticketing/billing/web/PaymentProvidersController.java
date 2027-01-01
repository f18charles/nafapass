package ticketing.billing.web;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.app.PaymentProvidersResponse;

@RestController
@RequestMapping("/api/v1/billing/payment-providers")
public class PaymentProvidersController {
    private final PaymentProviderRegistry providers;

    public PaymentProvidersController(PaymentProviderRegistry providers) {
        this.providers = providers;
    }

    @GetMapping
    public PaymentProvidersResponse list() {
        return new PaymentProvidersResponse(providers.configuredNames());
    }
}
