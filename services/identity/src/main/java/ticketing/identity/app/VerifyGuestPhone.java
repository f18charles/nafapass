package ticketing.identity.app;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import ticketing.identity.adapter.messaging.OutboxWriter;
import ticketing.identity.adapter.persistence.UserRepository;
import ticketing.identity.adapter.redis.OtpRateLimiter;
import ticketing.identity.adapter.redis.OtpStore;
import ticketing.identity.config.IdentityProperties;
import ticketing.identity.domain.PhoneNormalizer;
import ticketing.identity.domain.User;
import ticketing.identity.web.ApiException;
import ticketing.identity.web.MetricsRecorder;

@Service
public class VerifyGuestPhone {
    private final OtpStore otpStore;
    private final OtpRateLimiter rateLimiter;
    private final OutboxWriter outbox;
    private final TokenService tokens;
    private final UserRepository users;
    private final IdentityProperties properties;
    private final MetricsRecorder metrics;

    public VerifyGuestPhone(
        OtpStore otpStore,
        OtpRateLimiter rateLimiter,
        OutboxWriter outbox,
        TokenService tokens,
        UserRepository users,
        IdentityProperties properties,
        MetricsRecorder metrics
    ) {
        this.otpStore = otpStore;
        this.rateLimiter = rateLimiter;
        this.outbox = outbox;
        this.tokens = tokens;
        this.users = users;
        this.properties = properties;
        this.metrics = metrics;
    }

    @Transactional
    public void requestOtp(String rawPhone, String address, String requestId) {
        String phone = requirePhone(rawPhone);
        rateLimiter.checkAndConsume(phone, address);
        Instant now = Instant.now();
        String code = RandomTokens.newNumericCode(6);
        otpStore.store(phone, code, properties.getOtp().getTtl());
        Instant expiresAt = now.plus(properties.getOtp().getTtl());
        outbox.writeMessageRequested(
            phone,
            "sms",
            "guest_otp",
            Map.of("code", code),
            expiresAt,
            guestAggregateId(phone),
            requestId,
            now
        );
        metrics.incrementDomain("otp", "requested");
    }

    public TokenService.IssuedToken verifyOtp(
        String rawPhone,
        String code,
        String rawNationalId,
        String rawPassportNumber
    ) {
        String phone = requirePhone(rawPhone);
        String nationalId = normalizeId(rawNationalId);
        String passportNumber = normalizeId(rawPassportNumber);
        if (nationalId == null && passportNumber == null) {
            throw new ApiException(
                HttpStatus.BAD_REQUEST,
                "identity.invalid_request",
                "national_id or passport_number is required"
            );
        }
        consumeOtp(phone, code);
        return tokens.issueGuest(phone, nationalId, passportNumber, Instant.now());
    }

    private static String normalizeId(String value) {
        if (value == null || value.isBlank()) {
            return null;
        }
        return value.trim();
    }

    public String normalizeOrThrow(String rawPhone) {
        return requirePhone(rawPhone);
    }

    @Transactional
    public void setAccountPhone(AuthPrincipal principal, String rawPhone) {
        requireSession(principal);
        String phone = requirePhone(rawPhone);
        User user = users.findById(principal.userId())
            .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "identity.unauthenticated", "authentication required"));
        user.setPhone(phone, Instant.now());
        users.save(user);
    }

    @Transactional
    public void verifyAccountPhone(AuthPrincipal principal, String rawPhone, String code) {
        requireSession(principal);
        String phone = requirePhone(rawPhone);
        consumeOtp(phone, code);
        User user = users.findById(principal.userId())
            .orElseThrow(() -> new ApiException(HttpStatus.UNAUTHORIZED, "identity.unauthenticated", "authentication required"));
        Instant now = Instant.now();
        user.setPhone(phone, now);
        user.markPhoneVerified(now);
        users.save(user);
        metrics.incrementDomain("phone", "verified");
    }

    private void consumeOtp(String phone, String code) {
        if (code == null || code.isBlank()
            || otpStore.verify(phone, code.trim(), properties.getOtp().getMaxAttempts()) != OtpStore.VerificationResult.OK) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_otp", "invalid or expired code");
        }
    }

    private void requireSession(AuthPrincipal principal) {
        if (principal == null || !principal.isSession()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "identity.forbidden", "session required");
        }
    }

    private static String guestAggregateId(String phone) {
        return UUID.nameUUIDFromBytes(("guest_otp:" + phone).getBytes(StandardCharsets.UTF_8)).toString();
    }

    private String requirePhone(String rawPhone) {
        String phone = PhoneNormalizer.normalize(rawPhone);
        if (phone == null) {
            throw new ApiException(HttpStatus.BAD_REQUEST, "identity.invalid_phone", "invalid phone number");
        }
        return phone;
    }
}
