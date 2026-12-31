package ticketing.identity.app;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import ticketing.identity.adapter.persistence.OrganisationMemberRepository;
import ticketing.identity.adapter.persistence.UserRepository;
import ticketing.identity.domain.OrganisationMember;
import ticketing.identity.domain.User;
import ticketing.identity.web.ApiException;

@Service
public class SignIn {
    private final UserRepository users;
    private final OrganisationMemberRepository members;
    private final PasswordEncoder passwordEncoder;
    private final TokenService tokens;

    public SignIn(
        UserRepository users,
        OrganisationMemberRepository members,
        PasswordEncoder passwordEncoder,
        TokenService tokens
    ) {
        this.users = users;
        this.members = members;
        this.passwordEncoder = passwordEncoder;
        this.tokens = tokens;
    }

    public TokenService.IssuedToken signIn(String email, String password, String requestedOrgId) {
        String normalizedEmail = email.trim().toLowerCase();
        User user = users.findByEmailNormalized(normalizedEmail).orElse(null);
        if (user == null || !passwordEncoder.matches(password, user.getPasswordHash())) {
            throw new ApiException(HttpStatus.UNAUTHORIZED, "identity.invalid_credentials", "invalid credentials");
        }
        if (user.getEmailVerifiedAt() == null) {
            throw new ApiException(HttpStatus.FORBIDDEN, "identity.email_not_verified", "email address is not verified");
        }
        UUID orgId = selectOrganisation(user.getId(), requestedOrgId);
        return tokens.issueSession(user, orgId, Instant.now());
    }

    private UUID selectOrganisation(UUID userId, String requestedOrgId) {
        List<OrganisationMember> active = members.findByIdUserIdAndActiveTrue(userId);
        if (requestedOrgId != null && !requestedOrgId.isBlank()) {
            UUID requested;
            try {
                requested = UUID.fromString(requestedOrgId);
            } catch (IllegalArgumentException e) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_request", "invalid org_id");
            }
            boolean member = active.stream().anyMatch(m -> m.getOrgId().equals(requested));
            if (!member) {
                throw new ApiException(HttpStatus.FORBIDDEN, "identity.forbidden", "not an organisation member");
            }
            return requested;
        }
        if (active.size() == 1) {
            return active.get(0).getOrgId();
        }
        return null;
    }
}
