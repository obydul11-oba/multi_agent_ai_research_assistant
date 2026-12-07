package ai.researchworkspace.common.web;

import ai.researchworkspace.common.domain.ApiException;

/**
 * Optimistic concurrency over HTTP (blueprint Ch.20.1 "version in resources; PATCH requires If-Match").
 * The ETag of a versioned resource is its {@code version}, e.g. {@code "3"}.
 */
public final class Preconditions {
    public static final String PRECONDITION_REQUIRED = "PRECONDITION_REQUIRED";

    /** Parses {@code "3"}, {@code W/"3"} or {@code 3}; 428 when absent, 400 when not a version. */
    public static long requiredVersion(String ifMatch) {
        Long version = optionalVersion(ifMatch);
        if (version == null) {
            throw missing();
        }
        return version;
    }

    /**
     * As {@link #requiredVersion} but {@code null} when the header is absent, so the service can authorise the caller
     * before insisting on the header (an outsider gets 404, never 428).
     */
    public static Long optionalVersion(String ifMatch) {
        if (ifMatch == null || ifMatch.isBlank()) {
            return null;
        }
        String v = ifMatch.strip();
        if (v.startsWith("W/")) {
            v = v.substring(2);
        }
        if (v.length() >= 2 && v.startsWith("\"") && v.endsWith("\"")) {
            v = v.substring(1, v.length() - 1);
        }
        try {
            long version = Long.parseLong(v);
            if (version < 0) {
                throw new NumberFormatException();
            }
            return version;
        } catch (NumberFormatException e) {
            throw ApiException.badRequest("If-Match must be the resource version, e.g. \"3\"");
        }
    }

    /** 428 PRECONDITION_REQUIRED, for services that received no version. */
    public static ApiException missing() {
        return new ApiException(428, PRECONDITION_REQUIRED, "If-Match header with the resource version is required");
    }

    public static String etag(long version) {
        return "\"" + version + "\"";
    }

    private Preconditions() {}
}
