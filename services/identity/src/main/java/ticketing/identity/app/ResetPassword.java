package ticketing.identity.app;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.identity.adapter.messaging.OutboxWriter;
import ticketing.identity.adapter.persistence.UserRepository;
import ticketing.identity.adapter.redis.SessionStore;
import ticketing.identity.config.IdentityProperties;
import ticketing.identity.domain.User;
import ticketing.identity.web.ApiException;

@Service
public class ResetPassword {
    private static final String RESET_PREFIX = "identity:password_reset:";

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final StringRedisTemplate redis;
    private final SessionStore sessions;
    private final OutboxWriter outbox;
    private final IdentityProperties properties;

    public ResetPassword(
        UserRepository users,
        PasswordEncoder passwordEncoder,
        StringRedisTemplate redis,
        SessionStore sessions,
        OutboxWriter outbox,
        IdentityProperties properties
    ) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.redis = redis;
        this.sessions = sessions;
        this.outbox = outbox;
        this.properties = properties;
    }

    @Transactional
    public void requestReset(String email, String requestId) {
        String normalizedEmail = email.trim().toLowerCase();
        User user = users.findByEmailNormalized(normalizedEmail).orElse(null);
        if (user == null) {
            return;
        }
        Instant now = Instant.now();
        String token = RandomTokens.newToken();
        Instant expiresAt = now.plus(properties.getResetTokenTtl());
        long ttl = Math.max(1, properties.getResetTokenTtl().toSeconds());
        redis.opsForValue().set(RESET_PREFIX + RandomTokens.sha256(token), user.getId().toString(), ttl, TimeUnit.SECONDS);

        Map<String, Object> payload = Map.of(
            "token", token,
            "link", "/api/v1/identity/password-reset/confirm?token=" + token
        );
        outbox.writeMessageRequested(
            user.getEmail(),
            "email",
            "password_reset",
            payload,
            expiresAt,
            user.getId().toString(),
            requestId,
            now
        );
    }

    @Transactional
    public void confirmReset(String token, String newPassword) {
        String key = RESET_PREFIX + RandomTokens.sha256(token);
        String userId = redis.opsForValue().getAndDelete(key);
        if (userId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_reset_token", "invalid or expired reset token");
        }
        UUID id;
        try {
            id = UUID.fromString(userId);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_reset_token", "invalid or expired reset token");
        }
        User user = users.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_reset_token", "invalid or expired reset token"));
        user.setPasswordHash(passwordEncoder.encode(newPassword), Instant.now());
        users.save(user);
        sessions.revokeAll(id);
    }
}
