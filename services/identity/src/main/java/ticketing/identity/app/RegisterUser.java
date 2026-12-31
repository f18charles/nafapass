package ticketing.identity.app;

import java.time.Instant;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.identity.adapter.messaging.OutboxWriter;
import ticketing.identity.adapter.persistence.UserRepository;
import ticketing.identity.config.IdentityProperties;
import ticketing.identity.domain.PhoneNormalizer;
import ticketing.identity.domain.User;
import ticketing.identity.web.ApiException;
import ticketing.identity.web.MetricsRecorder;

@Service
public class RegisterUser {
    private static final String VERIFY_PREFIX = "identity:email_verify:";

    private final UserRepository users;
    private final PasswordEncoder passwordEncoder;
    private final StringRedisTemplate redis;
    private final OutboxWriter outbox;
    private final IdentityProperties properties;
    private final MetricsRecorder metrics;

    public RegisterUser(
        UserRepository users,
        PasswordEncoder passwordEncoder,
        StringRedisTemplate redis,
        OutboxWriter outbox,
        IdentityProperties properties,
        MetricsRecorder metrics
    ) {
        this.users = users;
        this.passwordEncoder = passwordEncoder;
        this.redis = redis;
        this.outbox = outbox;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Transactional
    public UUID register(String email, String password, String rawPhone, String requestId) {
        String normalizedEmail = email.trim().toLowerCase();
        if (users.existsByEmailNormalized(normalizedEmail)) {
            throw new ApiException(HttpStatus.CONFLICT, "identity.email_taken", "email already registered");
        }
        String phone = null;
        if (rawPhone != null && !rawPhone.isBlank()) {
            phone = PhoneNormalizer.normalize(rawPhone);
            if (phone == null) {
                throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_phone", "invalid phone number");
            }
        }
        Instant now = Instant.now();
        User user = User.create(normalizedEmail, normalizedEmail, passwordEncoder.encode(password), phone, now);
        try {
            users.saveAndFlush(user);
        } catch (DataIntegrityViolationException e) {
            throw new ApiException(HttpStatus.CONFLICT, "identity.email_taken", "email already registered");
        }

        String token = RandomTokens.newToken();
        Instant expiresAt = now.plus(properties.getEmailVerificationTtl());
        long ttl = Math.max(1, properties.getEmailVerificationTtl().toSeconds());
        redis.opsForValue().set(VERIFY_PREFIX + RandomTokens.sha256(token), user.getId().toString(), ttl, TimeUnit.SECONDS);

        Map<String, Object> payload = Map.of(
            "token", token,
            "link", "/api/v1/identity/email/verify?token=" + token
        );
        outbox.writeMessageRequested(
            user.getEmail(),
            "email",
            "email_verification",
            payload,
            expiresAt,
            user.getId().toString(),
            requestId,
            now
        );
        metrics.incrementDomain("user", "registered");
        return user.getId();
    }

    @Transactional
    public void verifyEmail(String token) {
        String key = VERIFY_PREFIX + RandomTokens.sha256(token);
        String userId = redis.opsForValue().getAndDelete(key);
        if (userId == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_verification_token", "invalid or expired token");
        }
        UUID id;
        try {
            id = UUID.fromString(userId);
        } catch (IllegalArgumentException e) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_verification_token", "invalid or expired token");
        }
        User user = users.findById(id)
            .orElseThrow(() -> new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_verification_token", "invalid or expired token"));
        if (user.getEmailVerifiedAt() == null) {
            user.markEmailVerified(Instant.now());
            users.save(user);
        }
    }

    static String iso(Instant instant) {
        return DateTimeFormatter.ISO_INSTANT.format(instant);
    }
}
