package ticketing.identity.app;

import com.nimbusds.jwt.JWTClaimsSet;
import java.text.ParseException;
import java.time.Duration;
import java.time.Instant;
import java.util.Date;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ticketing.identity.adapter.redis.SessionStore;
import ticketing.identity.config.IdentityProperties;
import ticketing.identity.config.SigningKeyService;
import ticketing.identity.domain.User;

@Service
public class TokenService {
    private final SigningKeyService keys;
    private final SessionStore sessions;
    private final IdentityProperties properties;

    public TokenService(SigningKeyService keys, SessionStore sessions, IdentityProperties properties) {
        this.keys = keys;
        this.sessions = sessions;
        this.properties = properties;
    }

    public IssuedToken issueSession(User user, UUID orgId, Instant now) {
        Duration ttl = properties.getJwt().getSessionTtl();
        String sid = sessions.create(user.getId(), ttl);
        Instant expiresAt = now.plus(ttl);
        JWTClaimsSet.Builder claims = baseClaims(user.getId().toString(), now, expiresAt)
            .claim("kind", "session")
            .claim("sid", sid);
        if (orgId != null) {
            claims.claim("org_id", orgId.toString());
        }
        if (user.getPhone() != null && user.getPhoneVerifiedAt() != null) {
            claims.claim("phone", user.getPhone());
        }
        if (user.isAdmin()) {
            claims.claim("admin", true);
        }
        String token = keys.sign(claims.build());
        return new IssuedToken(token, expiresAt, sid);
    }

    public IssuedToken issueGuest(
        String canonicalPhone,
        String nationalId,
        String passportNumber,
        Instant now
    ) {
        Duration ttl = properties.getJwt().getGuestTtl();
        Instant expiresAt = now.plus(ttl);
        JWTClaimsSet.Builder claims = baseClaims(canonicalPhone, now, expiresAt)
            .claim("kind", "guest")
            .claim("phone", canonicalPhone);
        if (nationalId != null) {
            claims.claim("national_id", nationalId);
        }
        if (passportNumber != null) {
            claims.claim("passport_number", passportNumber);
        }
        return new IssuedToken(keys.sign(claims.build()), expiresAt, null);
    }

    public ParsedToken verify(String token, Instant now) {
        try {
            JWTClaimsSet claims = keys.verify(token);
            if (claims.getIssuer() == null || !claims.getIssuer().equals(properties.getIssuer())) {
                throw new IllegalArgumentException("invalid token issuer");
            }
            Date expiration = claims.getExpirationTime();
            if (expiration == null || expiration.toInstant().isBefore(now)) {
                throw new IllegalArgumentException("token expired");
            }
            String subject = claims.getSubject();
            if (subject == null || subject.isBlank()) {
                throw new IllegalArgumentException("missing subject");
            }
            String kind = (String) claims.getClaim("kind");
            if (kind == null) {
                kind = "session";
            }
            String orgId = (String) claims.getClaim("org_id");
            String phone = (String) claims.getClaim("phone");
            String sid = (String) claims.getClaim("sid");
            boolean admin = Boolean.TRUE.equals(claims.getClaim("admin"));
            if ("session".equals(kind)) {
                if (sid == null || !sessions.exists(sid, UUID.fromString(subject))) {
                    throw new IllegalArgumentException("session is not active");
                }
            }
            UUID userUUID = "session".equals(kind) ? UUID.fromString(subject) : null;
            UUID orgUUID = orgId == null ? null : UUID.fromString(orgId);
            return new ParsedToken(subject, kind, userUUID, orgUUID, phone, sid, admin);
        } catch (ParseException | RuntimeException e) {
            throw new IllegalArgumentException("invalid token", e);
        }
    }

    public Map<String, Object> jwks() {
        return keys.jwks();
    }

    private JWTClaimsSet.Builder baseClaims(String subject, Instant now, Instant expiresAt) {
        return new JWTClaimsSet.Builder()
            .issuer(properties.getIssuer())
            .subject(subject)
            .issueTime(Date.from(now))
            .expirationTime(Date.from(expiresAt))
            .jwtID(UUID.randomUUID().toString());
    }

    public record IssuedToken(String token, Instant expiresAt, String sid) {}
    public record ParsedToken(String subject, String kind, UUID userId, UUID orgId, String phone, String sid, boolean admin) {}
}
