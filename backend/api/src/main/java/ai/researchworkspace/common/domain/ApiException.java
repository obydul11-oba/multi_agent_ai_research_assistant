package ai.researchworkspace.common.domain;

import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/**
 * A failure with a stable machine-readable code, rendered as RFC 9457 problem details (blueprint Ch.20.1).
 *
 * <p>Carries the HTTP status as a plain int so the business layer never imports HTTP framework types.
 */
public class ApiException extends RuntimeException {
    private final int status;
    private final String code;
    private final Map<String, Object> properties = new LinkedHashMap<>();

    public ApiException(int status, String code, String message) {
        super(message);
        if (status < 400 || status > 599) {
            throw new IllegalArgumentException("status must be an HTTP error status: " + status);
        }
        this.status = status;
        this.code = Objects.requireNonNull(code, "code");
    }

    public int status() { return status; }

    public String code() { return code; }

    /** Adds an extension member to the problem body (RFC 9457 section 3.2), e.g. the id of a stored request. */
    public ApiException with(String name, Object value) {
        properties.put(name, value);
        return this;
    }

    public Map<String, Object> properties() { return Collections.unmodifiableMap(properties); }

    public static ApiException notFound(String message) {
        return new ApiException(404, ErrorCodes.NOT_FOUND, message);
    }

    public static ApiException conflict(String code, String message) {
        return new ApiException(409, code, message);
    }

    public static ApiException badRequest(String message) {
        return new ApiException(400, ErrorCodes.VALIDATION_FAILED, message);
    }
}
