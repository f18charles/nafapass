package ticketing.billing;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import ticketing.billing.app.DepositService;
import ticketing.billing.config.BillingProperties;
import ticketing.billing.domain.Deposit;
import ticketing.billing.domain.DepositState;

class DepositArithmeticTests {
    private static final long FEE = 500_000;

    @Test
    void depositLessThanCostsRecordsShortfallAndApplied() {
        Deposit deposit = Deposit.due(UUID.randomUUID(), UUID.randomUUID(), 10_000_000, 200_000, "KES", Instant.now());
        deposit.applyCancellation(0, FEE, Instant.now());
        assertThat(deposit.getState()).isEqualTo(DepositState.applied);
        assertThat(deposit.getReturnedCents()).isZero();
        assertThat(deposit.getShortfallCents()).isEqualTo(300_000);
    }

    @Test
    void depositEqualToCostsIsFullyAppliedWithNoShortfall() {
        Deposit deposit = Deposit.due(UUID.randomUUID(), UUID.randomUUID(), 10_000_000, 600_000, "KES", Instant.now());
        deposit.applyCancellation(100_000, FEE, Instant.now());
        assertThat(deposit.getState()).isEqualTo(DepositState.applied);
        assertThat(deposit.getReturnedCents()).isZero();
        assertThat(deposit.getShortfallCents()).isZero();
    }

    @Test
    void depositGreaterThanCostsReturnsRemainder() {
        Deposit deposit = Deposit.due(UUID.randomUUID(), UUID.randomUUID(), 10_000_000, 700_000, "KES", Instant.now());
        deposit.applyCancellation(0, FEE, Instant.now());
        assertThat(deposit.getState()).isEqualTo(DepositState.returned);
        assertThat(deposit.getReturnedCents()).isEqualTo(200_000);
        assertThat(deposit.getShortfallCents()).isZero();
    }

    @Test
    void requiredDepositUsesFivePercentCeilingWithMinimum() {
        BillingProperties properties = new BillingProperties();
        DepositService service = new DepositService(null, null, null, null, null, properties, null, null);
        assertThat(service.requiredDeposit(1_000_000)).isEqualTo(200_000);
        assertThat(service.requiredDeposit(10_000_001)).isEqualTo(500_001);
        assertThat(service.requiredDeposit(10_000_000)).isEqualTo(500_000);
    }
}
