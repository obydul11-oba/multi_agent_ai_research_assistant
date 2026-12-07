package ai.researchworkspace.common.domain;

import java.util.Objects;

/**
 * A failure with a stable machine-readable code, rendered as RFC 9457 problem details (blueprint Ch.20.1).
 *
 * <p>Carries the HTTP status as a plain int so the business layer never imports HTTP framework types.
 */
public class ApiException extends RuntimeException {
    private final int status;
    private final String code;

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
