package ticketing.billing.adapter.persistence;

import jakarta.persistence.LockModeType;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ticketing.billing.domain.Deposit;

public interface DepositRepository extends JpaRepository<Deposit, UUID> {
    Optional<Deposit> findByEventId(UUID eventId);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Deposit d where d.id = :id")
    Optional<Deposit> findByIdForUpdate(@Param("id") UUID id);

    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select d from Deposit d where d.eventId = :eventId")
    Optional<Deposit> findByEventIdForUpdate(@Param("eventId") UUID eventId);

    @Query("select count(d) > 0 from Deposit d where d.orgId = :orgId and d.shortfallCents > 0 and d.shortfallPaidAt is null")
    boolean hasOpenShortfall(@Param("orgId") UUID orgId);
}
