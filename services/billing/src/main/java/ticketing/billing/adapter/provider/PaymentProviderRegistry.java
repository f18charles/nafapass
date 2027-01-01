package ticketing.billing.adapter.provider;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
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
        if (!provider.configured()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "billing.provider_not_configured", "payment provider is not configured");
        }
        return provider;
    }

    public PaymentProvider find(String name) {
        return providers.get(name);
    }

    public List<String> configuredNames() {
        return providers.values().stream()
            .filter(PaymentProvider::configured)
            .map(PaymentProvider::name)
            .sorted()
            .collect(Collectors.toList());
    }
}
