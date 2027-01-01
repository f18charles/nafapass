package ticketing.identity.app;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.identity.adapter.persistence.OrganisationMemberRepository;
import ticketing.identity.adapter.persistence.OrganisationRepository;
import ticketing.identity.adapter.persistence.UserRepository;
import ticketing.identity.domain.Organisation;
import ticketing.identity.domain.OrganisationMember;
import ticketing.identity.domain.OrganisationMember.MemberId;
import ticketing.identity.domain.OrganisationStatus;
import ticketing.identity.domain.Role;
import ticketing.identity.domain.User;
import ticketing.identity.web.ApiException;
import ticketing.identity.web.MetricsRecorder;

@Service
public class ManageOrganisations {
    private final OrganisationRepository organisations;
    private final OrganisationMemberRepository members;
    private final UserRepository users;
    private final MetricsRecorder metrics;

    public ManageOrganisations(
        OrganisationRepository organisations,
        OrganisationMemberRepository members,
        UserRepository users,
        MetricsRecorder metrics
    ) {
        this.organisations = organisations;
        this.members = members;
        this.users = users;
        this.metrics = metrics;
    }

    @Transactional
    public Organisation createOrganisation(AuthPrincipal principal, String name) {
        requireSession(principal);
        if (name == null || name.isBlank()) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.validation_failed", "organisation name is required");
        }
        Instant now = Instant.now();
        Organisation org = Organisation.create(name.trim(), principal.userId(), now);
        organisations.save(org);
        members.save(OrganisationMember.create(org.getId(), principal.userId(), Role.owner, now));
        metrics.incrementDomain("organisation", "created");
        return org;
    }

    @Transactional(readOnly = true)
    public List<Organisation> listOrganisations(AuthPrincipal principal) {
        requireSession(principal);
        return organisations.findActiveForUser(principal.userId());
    }

    @Transactional(readOnly = true)
    public List<Organisation> listOrganisersByStatus(AuthPrincipal principal, String rawStatus) {
        requireSession(principal);
        User caller = users.findById(principal.userId())
            .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "identity.unauthenticated", "authentication required"));
        if (!caller.isAdmin()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "identity.forbidden", "admin role required");
        }
        String statusValue = rawStatus == null || rawStatus.isBlank() ? "pending" : rawStatus;
        OrganisationStatus status;
        try {
            status = OrganisationStatus.valueOf(statusValue);
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_request", "invalid status");
        }
        return organisations.findByStatusOrderByCreatedAtAsc(status);
    }

    @Transactional
    public void decideOrganiser(AuthPrincipal principal, String rawOrgId, String decision) {
        requireSession(principal);
        User caller = users.findById(principal.userId())
            .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "identity.unauthenticated", "authentication required"));
        if (!caller.isAdmin()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "identity.forbidden", "admin role required");
        }
        UUID orgId = parseUuid(rawOrgId);
        Organisation org = organisations.findById(orgId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "identity.org_not_found", "organisation not found"));
        OrganisationStatus status;
        if ("approve".equals(decision)) {
            status = OrganisationStatus.approved;
        } else if ("reject".equals(decision)) {
            status = OrganisationStatus.rejected;
        } else {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_request", "decision must be approve or reject");
        }
        org.decide(status, caller.getId(), Instant.now());
        organisations.save(org);
        metrics.incrementDomain("organisation", status.name());
    }

    @Transactional
    public void addMember(AuthPrincipal principal, String rawOrgId, String rawUserId, String rawRole) {
        requireSession(principal);
        UUID orgId = parseUuid(rawOrgId);
        UUID targetUserId = parseUuid(rawUserId);
        Role role = parseRole(rawRole);
        Organisation org = organisations.findById(orgId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "identity.org_not_found", "organisation not found"));
        OrganisationMember caller = requireManager(orgId, principal.userId());
        if (role == Role.owner && caller.getRole() != Role.owner) {
            throw new ApiException(HttpStatus.FORBIDDEN, "identity.forbidden", "only an owner can add an owner");
        }
        if (!users.existsById(targetUserId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "identity.user_not_found", "user not found");
        }
        Instant now = Instant.now();
        OrganisationMember existing = members.findById(new MemberId(orgId, targetUserId)).orElse(null);
        if (existing == null) {
            members.save(OrganisationMember.create(org.getId(), targetUserId, role, now));
        } else {
            existing.reactivate(role, now);
            members.save(existing);
        }
        metrics.incrementDomain("organisation_member", "added");
    }

    @Transactional
    public void removeMember(AuthPrincipal principal, String rawOrgId, String rawUserId) {
        requireSession(principal);
        UUID orgId = parseUuid(rawOrgId);
        UUID targetUserId = parseUuid(rawUserId);
        if (!organisations.existsById(orgId)) {
            throw new ApiException(HttpStatus.NOT_FOUND, "identity.org_not_found", "organisation not found");
        }
        OrganisationMember caller = requireManager(orgId, principal.userId());
        OrganisationMember target = members.findByIdOrgIdAndIdUserIdAndActiveTrue(orgId, targetUserId)
            .orElseThrow(() -> new ApiException(HttpStatus.NOT_FOUND, "identity.member_not_found", "member not found"));
        if (target.getRole() == Role.owner && caller.getRole() != Role.owner) {
            throw new ApiException(HttpStatus.FORBIDDEN, "identity.forbidden", "only an owner can remove an owner");
        }
        long activeCount = members.findByIdOrgIdAndActiveTrue(orgId).size();
        if (target.getUserId().equals(principal.userId()) && activeCount <= 1) {
            throw new ApiException(HttpStatus.CONFLICT, "identity.last_member", "last member cannot remove themselves");
        }
        target.remove(Instant.now());
        members.save(target);
        metrics.incrementDomain("organisation_member", "removed");
    }

    private OrganisationMember requireManager(UUID orgId, UUID userId) {
        OrganisationMember caller = members.findByIdOrgIdAndIdUserIdAndActiveTrue(orgId, userId)
            .orElseThrow(() -> new ApiException(HttpStatus.FORBIDDEN, "identity.forbidden", "organisation membership required"));
        if (caller.getRole() != Role.owner && caller.getRole() != Role.organiser) {
            throw new ApiException(HttpStatus.FORBIDDEN, "identity.forbidden", "owner or organiser role required");
        }
        return caller;
    }

    private void requireSession(AuthPrincipal principal) {
        if (principal == null || !principal.isSession()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "identity.forbidden", "session required");
        }
    }

    private UUID parseUuid(String value) {
        try {
            return UUID.fromString(value);
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_request", "invalid identifier");
        }
    }

    private Role parseRole(String value) {
        try {
            return Role.valueOf(value);
        } catch (Exception e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_request", "invalid role");
        }
    }
}
