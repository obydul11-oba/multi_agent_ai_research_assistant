package ai.researchworkspace.execution.domain;

import java.time.Duration;
import java.util.random.RandomGenerator;

/**
 * Retry decision and backoff (blueprint Ch.13.3 "Retries"): TRANSIENT errors retry with exponential backoff and
 * jitter (about 10 s, 40 s, 160 s), honouring Retry-After; OUTPUT errors retry once; INPUT, POLICY and INTERNAL never.
 * Every retry also needs a free attempt: failed plus abandoned attempts below {@code max_attempts}.
 */
public final class RetryPolicy {
    public enum ErrorClass { TRANSIENT, OUTPUT, INPUT, POLICY, INTERNAL }

    private RetryPolicy() {}

    /**
     * @param errorClass        class reported by the worker (or TRANSIENT for a lost worker)
     * @param attemptsUsed      failed plus abandoned attempts so far, including the one that just ended
     * @param maxAttempts       from the agent's execution config
     * @param outputRetriesUsed earlier attempts that ended with an OUTPUT error (excluding this one)
     */
    public static boolean shouldRetry(ErrorClass errorClass, int attemptsUsed, int maxAttempts, int outputRetriesUsed) {
        if (attemptsUsed >= maxAttempts) {
            return false;
        }
        return switch (errorClass) {
            case TRANSIENT -> true;
            case OUTPUT -> outputRetriesUsed == 0;
            case INPUT, POLICY, INTERNAL -> false;
        };
    }

    /** About 10 s, 40 s, 160 s for retry 1, 2, 3 (x4 each), +-20 % jitter, never below Retry-After. */
    public static Duration backoff(int retryNumber, Duration retryAfter, RandomGenerator random) {
        long base = 10_000L * (long) Math.pow(4, Math.max(0, Math.min(retryNumber, 6) - 1));
        long jittered = Math.round(base * (0.8 + 0.4 * random.nextDouble()));
        Duration d = Duration.ofMillis(jittered);
        return retryAfter != null && retryAfter.compareTo(d) > 0 ? retryAfter : d;
    }

    public static ErrorClass parse(String value) {
        if (value == null) {
            return ErrorClass.INTERNAL;
        }
        try {
            return ErrorClass.valueOf(value);
        } catch (IllegalArgumentException e) {
            return ErrorClass.INTERNAL;
        }
    }
}
