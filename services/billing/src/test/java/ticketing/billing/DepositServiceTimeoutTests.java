package ticketing.billing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import ticketing.billing.adapter.persistence.DepositRepository;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.adapter.provider.ProviderException;
import ticketing.billing.app.AuthPrincipal;
import ticketing.billing.app.DepositResponse;
import ticketing.billing.app.DepositService;
import ticketing.billing.app.DepositTransaction;
import ticketing.billing.app.HandleCallback;
import ticketing.billing.app.IdempotencyGuard;
import ticketing.billing.app.PayDepositRequest;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Payment;
import ticketing.billing.web.MetricsRecorder;
import tools.jackson.databind.ObjectMapper;

class DepositServiceTimeoutTests {
    @Test
    void providerTimeoutKeepsPaymentPendingWithClientReference() {
        DepositRepository deposits = mock(DepositRepository.class);
        PaymentRepository payments = mock(PaymentRepository.class);
        PaymentProviderRegistry registry = mock(PaymentProviderRegistry.class);
        IdempotencyGuard idempotency = mock(IdempotencyGuard.class);
        HandleCallback handleCallback = mock(HandleCallback.class);
        MetricsRecorder metrics = mock(MetricsRecorder.class);
        PaymentProvider provider = mock(PaymentProvider.class);

        UUID eventId = UUID.randomUUID();
        UUID orgId = UUID.randomUUID();
        when(provider.name()).thenReturn("fake");
        when(deposits.findByEventId(eventId)).thenReturn(Optional.empty());
        when(deposits.save(any())).thenAnswer(invocation -> invocation.getArgument(0));
        when(idempotency.claim(anyString(), anyString(), any(), any())).thenReturn(Optional.empty());
        when(registry.require("fake")).thenReturn(provider);
        when(provider.initiatePayment(eq(200_000L), eq("KES"), isNull(), eq("http://callback"), anyString()))
            .thenThrow(new ProviderException("timeout"));
        when(payments.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        BillingProperties properties = new BillingProperties();
        properties.setCallbackUrl("http://callback");
        ObjectMapper objectMapper = new ObjectMapper();
        DepositTransaction transactions = new DepositTransaction(
            deposits, payments, registry, idempotency, properties, objectMapper
        );
        DepositService service = new DepositService(
            transactions, deposits, properties, metrics, handleCallback
        );
        PayDepositRequest request = new PayDepositRequest(
            eventId, orgId, 1_000_000, 200_000, "KES", "fake", null
        );
        UUID ownerId = UUID.randomUUID();
        AuthPrincipal principal = new AuthPrincipal(ownerId.toString(), "session", ownerId, false, null);
        DepositResponse response = service.pay(request, "key-1", Instant.now(), principal);

        assertThat(response.state()).isEqualTo("pending");
        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(payments, times(1)).save(captor.capture());
        assertThat(captor.getValue().getProviderRef()).isNotBlank();
        ArgumentCaptor<String> refCaptor = ArgumentCaptor.forClass(String.class);
        verify(provider, times(1)).initiatePayment(eq(200_000L), eq("KES"), isNull(), eq("http://callback"), refCaptor.capture());
        assertThat(captor.getValue().getProviderRef()).isEqualTo(refCaptor.getValue());
        verify(idempotency).store(anyString(), eq(202), any());
        verify(handleCallback, never()).matchEarlyCallbacks(anyString(), anyString(), any());
    }
}
