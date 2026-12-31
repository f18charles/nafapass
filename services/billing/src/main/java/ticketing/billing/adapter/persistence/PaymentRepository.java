package ticketing.billing.adapter.persistence;

import jakarta.persistence.LockModeType;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ticketing.billing.domain.Payment;
import ticketing.billing.domain.PaymentStatus;

public interface PaymentRepository extends JpaRepository<Payment, UUID> {
    Optional<Payment> findByProviderRef(String providerRef);
    List<Payment> findByInvoiceId(UUID invoiceId);
    List<Payment> findByInvoiceIdAndStatus(UUID invoiceId, PaymentStatus status);
    List<Payment> findByDepositId(UUID depositId);
    List<Payment> findByDepositIdAndStatus(UUID depositId, PaymentStatus status);
    List<Payment> findByOrderId(UUID orderId);
    List<Payment> findByOrderIdAndStatus(UUID orderId, PaymentStatus status);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.id = :id")
    Optional<Payment> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payment p where p.orderId = :orderId and p.status = :status order by p.createdAt asc")
    List<Payment> findSucceededByOrderIdForUpdate(@Param("orderId") UUID orderId, @Param("status") PaymentStatus status);

    @Query("select p from Payment p where p.status = :status and p.providerRef is not null and p.createdAt <= :cutoff")
    List<Payment> findPendingWithRefOlderThan(@Param("status") PaymentStatus status, @Param("cutoff") Instant cutoff);
}
