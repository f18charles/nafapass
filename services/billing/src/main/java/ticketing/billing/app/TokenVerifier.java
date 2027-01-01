package ticketing.billing.app;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSVerifier;
import com.nimbusds.jose.crypto.MACVerifier;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKMatcher;
import com.nimbusds.jose.jwk.JWKSelector;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.source.JWKSource;
import com.nimbusds.jose.jwk.source.RemoteJWKSet;
import com.nimbusds.jose.proc.SecurityContext;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import ticketing.billing.config.BillingProperties;

@Service
public class TokenVerifier {
    private final BillingProperties properties;
    private final JWKSource<SecurityContext> jwkSource;

    public TokenVerifier(BillingProperties properties) {
        this.properties = properties;
        try {
            String url = properties.getAuthJwksUrl();
            this.jwkSource = url == null || url.isBlank()
                ? null
                : new RemoteJWKSet<>(URI.create(url).toURL());
        } catch (Exception e) {
            throw new IllegalStateException("invalid AUTH_JWKS_URL", e);
        }
    }

    public Optional<AuthPrincipal> verify(String token, Instant now) {
        try {
            SignedJWT jwt = SignedJWT.parse(token);
            JWSAlgorithm alg = jwt.getHeader().getAlgorithm();
            JWSVerifier verifier;
            if (JWSAlgorithm.HS256.equals(alg)) {
                String secret = properties.getAuthJwtHmacSecret();
                if (secret == null || secret.isBlank()) {
                    return Optional.empty();
                }
                verifier = new MACVerifier(secret.getBytes(java.nio.charset.StandardCharsets.UTF_8));
            } else if (JWSAlgorithm.RS256.equals(alg)) {
                verifier = rsaVerifier(jwt);
                if (verifier == null) {
                    return Optional.empty();
                }
            } else {
                return Optional.empty();
            }
            if (!jwt.verify(verifier)) {
                return Optional.empty();
            }
            JWTClaimsSet claims = jwt.getJWTClaimsSet();
            if (claims.getIssuer() == null || !claims.getIssuer().equals(properties.getIssuer())) {
                return Optional.empty();
            }
            Date exp = claims.getExpirationTime();
            if (exp == null || exp.toInstant().isBefore(now)) {
                return Optional.empty();
            }
            String subject = claims.getSubject();
            if (subject == null || subject.isBlank()) {
                return Optional.empty();
            }
            String kind = claims.getStringClaim("kind");
            if (kind == null) {
                kind = "session";
            }
            boolean admin = Boolean.TRUE.equals(claims.getClaim("admin"));
            UUID userId = "session".equals(kind) ? UUID.fromString(subject) : null;
            String orgClaim = claims.getStringClaim("org_id");
            UUID orgId = orgClaim == null || orgClaim.isBlank() ? null : UUID.fromString(orgClaim);
            return Optional.of(new AuthPrincipal(subject, kind, userId, admin, orgId));
        } catch (Exception e) {
            return Optional.empty();
        }
    }

    private JWSVerifier rsaVerifier(SignedJWT jwt) throws Exception {
        if (jwkSource == null) {
            return null;
        }
        String kid = jwt.getHeader().getKeyID();
        JWKMatcher matcher = kid == null
            ? new JWKMatcher.Builder().build()
            : new JWKMatcher.Builder().keyID(kid).build();
        List<JWK> keys = jwkSource.get(new JWKSelector(matcher), null);
        for (JWK key : keys) {
            if (key instanceof RSAKey rsaKey) {
                return new RSASSAVerifier(rsaKey.toRSAPublicKey());
            }
        }
        return null;
    }
}
