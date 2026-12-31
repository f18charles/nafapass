package ticketing.identity.app;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.identity.adapter.persistence.OrganisationMemberRepository;
import ticketing.identity.adapter.persistence.OrganisationRepository;
import ticketing.identity.domain.Organisation;
import ticketing.identity.domain.OrganisationMember;
import ticketing.identity.domain.OrganisationStatus;
import ticketing.identity.domain.Role;

@Service
public class VerificationRpcService {
    private final OrganisationRepository organisations;
    private final OrganisationMemberRepository members;

    public VerificationRpcService(OrganisationRepository organisations, OrganisationMemberRepository members) {
        this.organisations = organisations;
        this.members = members;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> checkOrganiserApproval(String rawOrgId) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("approved", false);
        response.put("active_member", false);
        response.put("role", "");
        UUID orgId = parseUuidOrNull(rawOrgId);
        if (orgId == null) {
            return response;
        }
        Organisation org = organisations.findById(orgId).orElse(null);
        if (org == null) {
            return response;
        }
        List<OrganisationMember> active = members.findByIdOrgIdAndActiveTrue(orgId);
        response.put("approved", org.getStatus() == OrganisationStatus.approved);
        response.put("active_member", !active.isEmpty());
        response.put("role", active.isEmpty() ? "" : highestRole(active).name());
        return response;
    }

    @Transactional(readOnly = true)
    public Map<String, Object> verifyStaff(String rawUserId, String rawOrgId) {
        Map<String, Object> response = new LinkedHashMap<>();
        response.put("verified", false);
        response.put("active_member", false);
        response.put("role", "");
        UUID userId = parseUuidOrNull(rawUserId);
        UUID orgId = parseUuidOrNull(rawOrgId);
        if (userId == null || orgId == null) {
            return response;
        }
        Organisation org = organisations.findById(orgId).orElse(null);
        if (org == null) {
            return response;
        }
        OrganisationMember member = members.findByIdOrgIdAndIdUserIdAndActiveTrue(orgId, userId).orElse(null);
        if (member == null) {
            return response;
        }
        response.put("active_member", true);
        response.put("role", member.getRole().name());
        response.put("verified", org.getStatus() == OrganisationStatus.approved);
        return response;
    }

    private static Role highestRole(List<OrganisationMember> active) {
        Role highest = Role.staff;
        for (OrganisationMember member : active) {
            if (rank(member.getRole()) > rank(highest)) {
                highest = member.getRole();
            }
        }
        return highest;
    }

    private static int rank(Role role) {
        return switch (role) {
            case owner -> 3;
            case organiser -> 2;
            case staff -> 1;
        };
    }

    private static UUID parseUuidOrNull(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException e) {
            return null;
        }
    }
}
