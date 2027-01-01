package ticketing.identity.adapter.persistence;

import java.util.List;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import ticketing.identity.domain.Organisation;
import ticketing.identity.domain.OrganisationStatus;

public interface OrganisationRepository extends JpaRepository<Organisation, UUID> {
    @Query("""
        select o from Organisation o
        join OrganisationMember m on m.id.orgId = o.id
        where m.id.userId = :userId and m.active = true
        order by o.createdAt asc
        """)
    List<Organisation> findActiveForUser(@Param("userId") UUID userId);

    List<Organisation> findByStatusOrderByCreatedAtAsc(OrganisationStatus status);
}
