package ticketing.billing;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;
import ticketing.billing.app.BillingEventsConsumer;

class RetryBackoffTests {
    @Test
    void retryDelayBacksOffAndCaps() {
        assertThat(BillingEventsConsumer.retryDelayMillis(1)).isEqualTo(500);
        assertThat(BillingEventsConsumer.retryDelayMillis(2)).isEqualTo(1000);
        assertThat(BillingEventsConsumer.retryDelayMillis(3)).isEqualTo(2000);
        assertThat(BillingEventsConsumer.retryDelayMillis(4)).isEqualTo(4000);
        assertThat(BillingEventsConsumer.retryDelayMillis(10)).isEqualTo(5000);
    }
}
