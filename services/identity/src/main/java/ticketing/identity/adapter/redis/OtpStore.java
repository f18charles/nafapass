package ticketing.identity.adapter.redis;

import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import ticketing.identity.app.RandomTokens;

@Component
public class OtpStore {
    private static final String OTP_PREFIX = "identity:otp:";
    private static final DefaultRedisScript<String> VERIFY_SCRIPT = new DefaultRedisScript<>(
        """
        local key = KEYS[1]
        local provided = ARGV[1]
        local maxAttempts = tonumber(ARGV[2])
        local existing = redis.call('HGET', key, 'code_hash')
        if not existing then
          return 'missing'
        end
        local attempts = tonumber(redis.call('HGET', key, 'attempts') or '0')
        if attempts >= maxAttempts then
          redis.call('DEL', key)
          return 'exhausted'
        end
        if existing == provided then
          redis.call('DEL', key)
          return 'ok'
        end
        attempts = attempts + 1
        if attempts >= maxAttempts then
          redis.call('DEL', key)
          return 'exhausted'
        end
        redis.call('HSET', key, 'attempts', tostring(attempts))
        return 'invalid'
        """,
        String.class
    );

    private final StringRedisTemplate redis;

    public OtpStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public void store(String canonicalPhone, String code, Duration ttl) {
        String key = OTP_PREFIX + canonicalPhone;
        String codeHash = RandomTokens.sha256(code);
        long seconds = Math.max(1, ttl.toSeconds());
        redis.opsForHash().putAll(key, java.util.Map.of("code_hash", codeHash, "attempts", "0"));
        redis.expire(key, Duration.ofSeconds(seconds));
    }

    public VerificationResult verify(String canonicalPhone, String code, int maxAttempts) {
        String key = OTP_PREFIX + canonicalPhone;
        String result = redis.execute(
            VERIFY_SCRIPT,
            List.of(key),
            RandomTokens.sha256(code),
            Integer.toString(maxAttempts)
        );
        if ("ok".equals(result)) {
            return VerificationResult.OK;
        }
        return VerificationResult.INVALID;
    }

    public enum VerificationResult {
        OK,
        INVALID
    }
}
