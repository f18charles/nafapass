package ticketing.identity.adapter.redis;

import java.time.Duration;
import java.util.Set;
import java.util.UUID;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.stereotype.Component;

@Component
public class SessionStore {
    private static final String SESSION_PREFIX = "identity:session:";
    private static final String USER_SESSIONS_PREFIX = "identity:user_sessions:";

    private final StringRedisTemplate redis;

    public SessionStore(StringRedisTemplate redis) {
        this.redis = redis;
    }

    public String create(UUID userId, Duration ttl) {
        String sid = UUID.randomUUID().toString();
        redis.opsForValue().set(SESSION_PREFIX + sid, userId.toString(), ttl);
        String userKey = USER_SESSIONS_PREFIX + userId;
        redis.opsForSet().add(userKey, sid);
        redis.expire(userKey, ttl.plus(Duration.ofHours(1)));
        return sid;
    }

    public boolean exists(String sid, UUID userId) {
        if (sid == null || sid.isBlank()) {
            return false;
        }
        String value = redis.opsForValue().get(SESSION_PREFIX + sid);
        return value != null && value.equals(userId.toString());
    }

    public void revokeAll(UUID userId) {
        String userKey = USER_SESSIONS_PREFIX + userId;
        Set<String> sids = redis.opsForSet().members(userKey);
        if (sids != null) {
            for (String sid : sids) {
                redis.delete(SESSION_PREFIX + sid);
            }
        }
        redis.delete(userKey);
    }
}
