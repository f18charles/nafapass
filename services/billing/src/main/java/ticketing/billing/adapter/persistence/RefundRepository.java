package ticketing.billing.adapter.persistence;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ticketing.billing.domain.Refund;
import ticketing.billing.domain.RefundStatus;

public interface RefundRepository extends JpaRepository<Refund, UUID> {
    Optional<Refund> findByPaymentIdAndReason(UUID paymentId, String reason);
    List<Refund> findByPaymentId(UUID paymentId);
    List<Refund> findByOrderId(UUID orderId);
    List<Refund> findByEventId(UUID eventId);
    List<Refund> findByStatusIn(Collection<RefundStatus> statuses);
    List<Refund> findByEventIdAndStatusIn(UUID eventId, Collection<RefundStatus> statuses);
    Optional<Refund> findByOrderIdAndReason(UUID orderId, String reason);

    @Query("select r from Refund r where r.status in :statuses and r.nextAttemptAt is not null and r.nextAttemptAt <= :now order by r.nextAttemptAt asc")
    List<Refund> findDueForRetry(@Param("statuses") Collection<RefundStatus> statuses, @Param("now") Instant now);

    @Query("select coalesce(sum(r.amountCents), 0) from Refund r where r.paymentId = :paymentId")
    long sumReservedByPaymentId(@Param("paymentId") UUID paymentId);

    @Query("select r from Refund r where r.status in :statuses order by r.createdAt asc")
    List<Refund> findAdminQueue(@Param("statuses") Collection<RefundStatus> statuses);
}
