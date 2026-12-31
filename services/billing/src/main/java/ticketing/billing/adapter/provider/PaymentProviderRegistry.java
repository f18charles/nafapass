package ticketing.billing.adapter.provider;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import ticketing.billing.web.ApiException;

@Component
public class PaymentProviderRegistry {
    private final Map<String, PaymentProvider> providers = new HashMap<>();

    public PaymentProviderRegistry(List<PaymentProvider> providerList) {
        for (PaymentProvider provider : providerList) {
            providers.put(provider.name(), provider);
        }
    }

    public PaymentProvider require(String name) {
        PaymentProvider provider = providers.get(name);
        if (provider == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.invalid_provider", "unsupported payment provider");
        }
        return provider;
    }

    public PaymentProvider find(String name) {
        return providers.get(name);
    }
}
