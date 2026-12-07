package ai.researchworkspace.common.repository;

import ai.researchworkspace.common.domain.RateLimiter;
import java.time.Duration;
import java.util.List;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

/** Fixed-window counter in Redis: one atomic Lua call per hit, keys prefixed {@code rw:rl:}. */
@Repository
public class RedisRateLimiter implements RateLimiter {
    private static final String PREFIX = "rw:rl:";

    // INCR, set the window TTL on first hit, return {count, ttl_ms}.
    private static final RedisScript<List> HIT = RedisScript.of("""
            local c = redis.call('INCR', KEYS[1])
            if c == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            local ttl = redis.call('PTTL', KEYS[1])
            if ttl < 0 then redis.call('PEXPIRE', KEYS[1], ARGV[1]); ttl = tonumber(ARGV[1]) end
            return {c, ttl}
            """, List.class);

    private final StringRedisTemplate redis;

    public RedisRateLimiter(StringRedisTemplate redis) {
        this.redis = redis;
    }

    @Override
    public Decision hit(String key, int limit, Duration window) {
        List<?> r = redis.execute(HIT, List.of(PREFIX + key), Long.toString(window.toMillis()));
        long count = ((Number) r.get(0)).longValue();
        long ttlMs = ((Number) r.get(1)).longValue();
        boolean allowed = count <= limit;
        return new Decision(allowed, count, allowed ? 0 : ceilSeconds(ttlMs));
    }

    @Override
    public Decision peek(String key, int limit) {
        String value = redis.opsForValue().get(PREFIX + key);
        long count = value == null ? 0 : Long.parseLong(value);
        if (count < limit) {
            return new Decision(true, count, 0);
        }
        Long ttlMs = redis.getExpire(PREFIX + key, java.util.concurrent.TimeUnit.MILLISECONDS);
        return new Decision(false, count, ceilSeconds(ttlMs == null ? 1000 : ttlMs));
    }

    @Override
    public void reset(String key) {
        redis.delete(PREFIX + key);
    }

    private static long ceilSeconds(long ms) {
        return Math.max(1, (ms + 999) / 1000);
    }
}
