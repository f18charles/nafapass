package ticketing.identity.adapter.persistence;

import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.data.jpa.repository.JpaRepository;
import ticketing.identity.domain.OrganisationMember;
import ticketing.identity.domain.OrganisationMember.MemberId;

public interface OrganisationMemberRepository extends JpaRepository<OrganisationMember, MemberId> {
    Optional<OrganisationMember> findByIdOrgIdAndIdUserIdAndActiveTrue(UUID orgId, UUID userId);
    List<OrganisationMember> findByIdOrgIdAndActiveTrue(UUID orgId);
    List<OrganisationMember> findByIdUserIdAndActiveTrue(UUID userId);
}
