package ai.researchworkspace.common.domain;

/** 429 with a {@code Retry-After} header (blueprint Ch.20.1 "Rate limits"). */
public class RateLimitedException extends ApiException {
    private final long retryAfterSeconds;

    public RateLimitedException(String message, long retryAfterSeconds) {
        super(429, ErrorCodes.RATE_LIMITED, message);
        this.retryAfterSeconds = Math.max(1, retryAfterSeconds);
    }

    public long retryAfterSeconds() { return retryAfterSeconds; }
}
