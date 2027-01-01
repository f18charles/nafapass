package ticketing.billing.config;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

@ConfigurationProperties(prefix = "billing")
public class BillingProperties {
    private String issuer = "nafapass-identity";
    private String authJwksUrl = "";
    private String authJwtHmacSecret = "";
    private boolean authDisabled = false;
    private String invoiceLinkHmacSecret = "";
    private String rabbitmqUrl = "amqp://guest:guest@localhost:5672/%2f";
    private String rabbitmqExchange = ".events";
    private String rabbitmqDlqExchange = ".billing";
    private String rabbitmqDlqQueue = ".billing.dlq";
    private String rabbitmqDlqRoutingKey = "billing.dlq";
    private int consumerMaxAttempts = 5;
    private long outboxPollMs = 500;
    private boolean consumerEnabled = true;
    private Duration reconcileDelay = Duration.ofSeconds(30);
    private Duration reconcileMinAge = Duration.ofSeconds(30);
    private String fakeProviderBaseUrl = "http://localhost:8091";
    private String fakeProviderWebhookSecret = "";
    private String callbackUrl = "http://localhost:8083/api/v1/billing/callbacks/fake";
    private Duration providerTimeout = Duration.ofSeconds(5);
    private long depositMinCents = 200_000;
    private long depositRateBps = 500;
    private long cancellationFeeCents = 500_000;
    private long minTicketPriceCents = 10_000;
    private long platformFeeBps = 1_000;
    private int refundMaxAttempts = 3;
    private Duration refundRetryBaseDelay = Duration.ofMinutes(1);
    private long refundRetryPollMs = 5000;

    public String getIssuer() { return issuer; }
    public void setIssuer(String issuer) { this.issuer = issuer; }
    public String getAuthJwksUrl() { return authJwksUrl; }
    public void setAuthJwksUrl(String authJwksUrl) { this.authJwksUrl = authJwksUrl; }
    public String getAuthJwtHmacSecret() { return authJwtHmacSecret; }
    public void setAuthJwtHmacSecret(String authJwtHmacSecret) { this.authJwtHmacSecret = authJwtHmacSecret; }
    public boolean isAuthDisabled() { return authDisabled; }
    public void setAuthDisabled(boolean authDisabled) { this.authDisabled = authDisabled; }
    public String getInvoiceLinkHmacSecret() { return invoiceLinkHmacSecret; }
    public void setInvoiceLinkHmacSecret(String invoiceLinkHmacSecret) { this.invoiceLinkHmacSecret = invoiceLinkHmacSecret; }
    public String getRabbitmqUrl() { return rabbitmqUrl; }
    public void setRabbitmqUrl(String rabbitmqUrl) { this.rabbitmqUrl = rabbitmqUrl; }
    public String getRabbitmqExchange() { return rabbitmqExchange; }
    public void setRabbitmqExchange(String rabbitmqExchange) { this.rabbitmqExchange = rabbitmqExchange; }
    public String getRabbitmqDlqExchange() { return rabbitmqDlqExchange; }
    public void setRabbitmqDlqExchange(String rabbitmqDlqExchange) { this.rabbitmqDlqExchange = rabbitmqDlqExchange; }
    public String getRabbitmqDlqQueue() { return rabbitmqDlqQueue; }
    public void setRabbitmqDlqQueue(String rabbitmqDlqQueue) { this.rabbitmqDlqQueue = rabbitmqDlqQueue; }
    public String getRabbitmqDlqRoutingKey() { return rabbitmqDlqRoutingKey; }
    public void setRabbitmqDlqRoutingKey(String rabbitmqDlqRoutingKey) { this.rabbitmqDlqRoutingKey = rabbitmqDlqRoutingKey; }
    public int getConsumerMaxAttempts() { return consumerMaxAttempts; }
    public void setConsumerMaxAttempts(int consumerMaxAttempts) { this.consumerMaxAttempts = consumerMaxAttempts; }
    public long getOutboxPollMs() { return outboxPollMs; }
    public void setOutboxPollMs(long outboxPollMs) { this.outboxPollMs = outboxPollMs; }
    public boolean isConsumerEnabled() { return consumerEnabled; }
    public void setConsumerEnabled(boolean consumerEnabled) { this.consumerEnabled = consumerEnabled; }
    public Duration getReconcileDelay() { return reconcileDelay; }
    public void setReconcileDelay(Duration reconcileDelay) { this.reconcileDelay = reconcileDelay; }
    public Duration getReconcileMinAge() { return reconcileMinAge; }
    public void setReconcileMinAge(Duration reconcileMinAge) { this.reconcileMinAge = reconcileMinAge; }
    public String getFakeProviderBaseUrl() { return fakeProviderBaseUrl; }
    public void setFakeProviderBaseUrl(String fakeProviderBaseUrl) { this.fakeProviderBaseUrl = fakeProviderBaseUrl; }
    public String getFakeProviderWebhookSecret() { return fakeProviderWebhookSecret; }
    public void setFakeProviderWebhookSecret(String fakeProviderWebhookSecret) { this.fakeProviderWebhookSecret = fakeProviderWebhookSecret; }
    public String getCallbackUrl() { return callbackUrl; }
    public void setCallbackUrl(String callbackUrl) { this.callbackUrl = callbackUrl; }
    public Duration getProviderTimeout() { return providerTimeout; }
    public void setProviderTimeout(Duration providerTimeout) { this.providerTimeout = providerTimeout; }
    public long getDepositMinCents() { return depositMinCents; }
    public void setDepositMinCents(long depositMinCents) { this.depositMinCents = depositMinCents; }
    public long getDepositRateBps() { return depositRateBps; }
    public void setDepositRateBps(long depositRateBps) { this.depositRateBps = depositRateBps; }
    public long getCancellationFeeCents() { return cancellationFeeCents; }
    public void setCancellationFeeCents(long cancellationFeeCents) { this.cancellationFeeCents = cancellationFeeCents; }
    public long getMinTicketPriceCents() { return minTicketPriceCents; }
    public void setMinTicketPriceCents(long minTicketPriceCents) { this.minTicketPriceCents = minTicketPriceCents; }
    public long getPlatformFeeBps() { return platformFeeBps; }
    public void setPlatformFeeBps(long platformFeeBps) { this.platformFeeBps = platformFeeBps; }
    public int getRefundMaxAttempts() { return refundMaxAttempts; }
    public void setRefundMaxAttempts(int refundMaxAttempts) { this.refundMaxAttempts = refundMaxAttempts; }
    public Duration getRefundRetryBaseDelay() { return refundRetryBaseDelay; }
    public void setRefundRetryBaseDelay(Duration refundRetryBaseDelay) { this.refundRetryBaseDelay = refundRetryBaseDelay; }
    public long getRefundRetryPollMs() { return refundRetryPollMs; }
    public void setRefundRetryPollMs(long refundRetryPollMs) { this.refundRetryPollMs = refundRetryPollMs; }
}
