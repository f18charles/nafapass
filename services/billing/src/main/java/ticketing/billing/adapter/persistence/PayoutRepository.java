package ticketing.billing.adapter.persistence;

import jakarta.persistence.LockModeType;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ticketing.billing.domain.Payout;

public interface PayoutRepository extends JpaRepository<Payout, UUID> {
    Optional<Payout> findByEventId(UUID eventId);
    List<Payout> findAllByOrderByCreatedAtAsc();
    List<Payout> findByEventIdOrderByCreatedAtAsc(UUID eventId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select p from Payout p where p.id = :id")
    Optional<Payout> findByIdForUpdate(@Param("id") UUID id);
}
