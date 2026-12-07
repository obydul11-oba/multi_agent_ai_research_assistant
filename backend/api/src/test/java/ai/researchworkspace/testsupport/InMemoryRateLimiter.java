package ai.researchworkspace.testsupport;

import ai.researchworkspace.common.domain.RateLimiter;
import java.time.Duration;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;

/** Test double: counts never expire, which is fine within one test. */
public class InMemoryRateLimiter implements RateLimiter {
    private final Map<String, Long> counts = new ConcurrentHashMap<>();

    @Override
    public Decision hit(String key, int limit, Duration window) {
        long c = counts.merge(key, 1L, Long::sum);
        return new Decision(c <= limit, c, c <= limit ? 0 : window.toSeconds());
    }

    @Override
    public Decision peek(String key, int limit) {
        long c = counts.getOrDefault(key, 0L);
        return new Decision(c < limit, c, c < limit ? 0 : 900);
    }

    @Override
    public void reset(String key) {
        counts.remove(key);
    }

    public long count(String keyPrefix) {
        return counts.entrySet().stream().filter(e -> e.getKey().startsWith(keyPrefix))
                .mapToLong(Map.Entry::getValue).sum();
    }
}
