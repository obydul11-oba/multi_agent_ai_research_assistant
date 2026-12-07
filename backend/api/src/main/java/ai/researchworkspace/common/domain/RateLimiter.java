package ai.researchworkspace.common.domain;

import java.time.Duration;

/**
 * Fixed-window counters (blueprint Ch.25.1 "Rate limiting"). Implemented over Redis in the data layer so every API
 * instance shares the same counts.
 */
public interface RateLimiter {

    /** Result of a counter operation. {@code retryAfterSeconds} is 0 when allowed. */
    record Decision(boolean allowed, long count, long retryAfterSeconds) {}

    /** Adds one hit to {@code key} and reports whether the total is still within {@code limit} for the window. */
    Decision hit(String key, int limit, Duration window);

    /** Reports whether {@code key} is already at or above {@code limit}, without adding a hit. */
    Decision peek(String key, int limit);

    void reset(String key);
}
