package ticketing.identity.adapter.redis;

import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Component;
import ticketing.identity.config.IdentityProperties;
import ticketing.identity.web.ApiException;

@Component
public class OtpRateLimiter {
    private static final DefaultRedisScript<Long> INCREMENT_SCRIPT = new DefaultRedisScript<>(
        """
        local count = redis.call('INCR', KEYS[1])
        if count == 1 then
          redis.call('PEXPIRE', KEYS[1], ARGV[1])
        end
        return count
        """,
        Long.class
    );

    private final StringRedisTemplate redis;
    private final IdentityProperties properties;

    public OtpRateLimiter(StringRedisTemplate redis, IdentityProperties properties) {
        this.redis = redis;
        this.properties = properties;
    }

    public void checkAndConsume(String canonicalPhone, String address) {
        IdentityProperties.Otp otp = properties.getOtp();
        long phoneCount = increment(
            "identity:ratelimit:otp:phone:" + canonicalPhone,
            otp.getPhoneWindow()
        );
        if (phoneCount > otp.getPhoneLimit()) {
            throw rateLimited();
        }
        long addressCount = increment(
            "identity:ratelimit:otp:ip:" + address,
            otp.getIpWindow()
        );
        if (addressCount > otp.getIpLimit()) {
            throw rateLimited();
        }
        String day = DateTimeFormatter.ofPattern("yyyyMMdd").withZone(ZoneOffset.UTC).format(Instant.now());
        long spendCount = increment(
            "identity:ratelimit:otp:spend:" + day,
            otp.getSpendWindow()
        );
        if (spendCount > otp.getSpendCap()) {
            throw rateLimited();
        }
    }

    private long increment(String key, Duration window) {
        Long count = redis.execute(
            INCREMENT_SCRIPT,
            List.of(key),
            Long.toString(Math.max(1000, window.toMillis()))
        );
        return count == null ? 0 : count;
    }

    private ApiException rateLimited() {
        return new ApiException(HttpStatus.TOO_MANY_REQUESTS, "identity.rate_limited", "too many requests");
    }
}
