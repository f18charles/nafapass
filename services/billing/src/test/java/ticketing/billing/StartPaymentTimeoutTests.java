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
import ticketing.billing.adapter.persistence.InvoiceRepository;
import ticketing.billing.adapter.persistence.PaymentRepository;
import ticketing.billing.adapter.provider.PaymentProvider;
import ticketing.billing.adapter.provider.PaymentProviderRegistry;
import ticketing.billing.adapter.provider.ProviderException;
import ticketing.billing.adapter.provider.ProviderPayment;
import ticketing.billing.app.AuthPrincipal;
import ticketing.billing.app.HandleCallback;
import ticketing.billing.app.IdempotencyGuard;
import ticketing.billing.app.PaymentResponse;
import ticketing.billing.app.StartPayment;
import ticketing.billing.app.StartPaymentRequest;
import ticketing.billing.app.StartPaymentTransaction;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Invoice;
import ticketing.billing.domain.Payment;
import ticketing.billing.domain.PaymentStatus;
import ticketing.billing.web.MetricsRecorder;
import tools.jackson.databind.ObjectMapper;

class StartPaymentTimeoutTests {
    @Test
    void providerTimeoutKeepsPaymentPendingAndDoesNotChargeAgain() {
        InvoiceRepository invoices = mock(InvoiceRepository.class);
        PaymentRepository payments = mock(PaymentRepository.class);
        PaymentProviderRegistry registry = mock(PaymentProviderRegistry.class);
        IdempotencyGuard idempotency = mock(IdempotencyGuard.class);
        MetricsRecorder metrics = mock(MetricsRecorder.class);
        PaymentProvider provider = mock(PaymentProvider.class);

        UUID orderId = UUID.randomUUID();
        Invoice invoice = Invoice.create(
            "INV-000001", orderId, UUID.randomUUID(), 10000, "KES", false,
            ticketing.billing.domain.InvoiceStatus.open, "invoice_v1", "{}", Instant.now()
        );
        when(invoices.findByOrderId(orderId)).thenReturn(Optional.of(invoice));
        when(idempotency.claim(anyString(), anyString(), any(), any())).thenReturn(Optional.empty());
        when(registry.require("fake")).thenReturn(provider);
        when(provider.initiatePayment(eq(10000L), eq("KES"), isNull(), eq("http://callback"), anyString()))
            .thenThrow(new ProviderException("timeout"));
        when(payments.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        BillingProperties properties = new BillingProperties();
        properties.setCallbackUrl("http://callback");
        ObjectMapper objectMapper = new ObjectMapper();
        StartPaymentTransaction transactions = new StartPaymentTransaction(
            invoices, payments, registry, idempotency, properties, objectMapper
        );
        StartPayment service = new StartPayment(
            transactions, properties, metrics, mock(HandleCallback.class)
        );
        StartPaymentRequest request = new StartPaymentRequest(orderId, 10000, "KES", "fake", null);
        UUID ownerId = UUID.randomUUID();
        AuthPrincipal principal = new AuthPrincipal(ownerId.toString(), "session", ownerId, false, null);
        PaymentResponse response = service.start(request, "key-1", Instant.now(), principal);

        assertThat(response.status()).isEqualTo(PaymentStatus.pending.name());
        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(payments, times(1)).save(captor.capture());
        assertThat(captor.getValue().getProviderRef()).isNotBlank();
        ArgumentCaptor<String> refCaptor = ArgumentCaptor.forClass(String.class);
        verify(provider, times(1)).initiatePayment(eq(10000L), eq("KES"), isNull(), eq("http://callback"), refCaptor.capture());
        assertThat(captor.getValue().getProviderRef()).isEqualTo(refCaptor.getValue());
        verify(idempotency).store(anyString(), eq(202), any());
        verify(provider, never()).queryPayment(anyString());
    }

    @Test
    void providerReportedFailureMarksPaymentFailed() {
        InvoiceRepository invoices = mock(InvoiceRepository.class);
        PaymentRepository payments = mock(PaymentRepository.class);
        PaymentProviderRegistry registry = mock(PaymentProviderRegistry.class);
        IdempotencyGuard idempotency = mock(IdempotencyGuard.class);
        MetricsRecorder metrics = mock(MetricsRecorder.class);
        PaymentProvider provider = mock(PaymentProvider.class);

        UUID orderId = UUID.randomUUID();
        Invoice invoice = Invoice.create(
            "INV-000002", orderId, UUID.randomUUID(), 10000, "KES", false,
            ticketing.billing.domain.InvoiceStatus.open, "invoice_v1", "{}", Instant.now()
        );
        when(invoices.findByOrderId(orderId)).thenReturn(Optional.of(invoice));
        when(idempotency.claim(anyString(), anyString(), any(), any())).thenReturn(Optional.empty());
        when(registry.require("fake")).thenReturn(provider);
        when(provider.initiatePayment(eq(10000L), eq("KES"), isNull(), eq("http://callback"), anyString()))
            .thenAnswer(invocation -> new ProviderPayment(invocation.getArgument(4), "failed", 10000, "KES"));
        when(payments.save(any(Payment.class))).thenAnswer(invocation -> invocation.getArgument(0));

        BillingProperties properties = new BillingProperties();
        properties.setCallbackUrl("http://callback");
        ObjectMapper objectMapper = new ObjectMapper();
        StartPaymentTransaction transactions = new StartPaymentTransaction(
            invoices, payments, registry, idempotency, properties, objectMapper
        );
        StartPayment service = new StartPayment(
            transactions, properties, metrics, mock(HandleCallback.class)
        );
        StartPaymentRequest request = new StartPaymentRequest(orderId, 10000, "KES", "fake", null);
        UUID ownerId = UUID.randomUUID();
        AuthPrincipal principal = new AuthPrincipal(ownerId.toString(), "session", ownerId, false, null);
        PaymentResponse response = service.start(request, "key-failed", Instant.now(), principal);

        assertThat(response.status()).isEqualTo(PaymentStatus.failed.name());
        ArgumentCaptor<Payment> captor = ArgumentCaptor.forClass(Payment.class);
        verify(payments, times(2)).save(captor.capture());
        assertThat(captor.getValue().getStatus()).isEqualTo(PaymentStatus.failed);
        ArgumentCaptor<String> refCaptor = ArgumentCaptor.forClass(String.class);
        verify(provider, times(1)).initiatePayment(
            eq(10000L), eq("KES"), isNull(), eq("http://callback"), refCaptor.capture()
        );
        assertThat(captor.getValue().getProviderRef()).isEqualTo(refCaptor.getValue());
    }
}
