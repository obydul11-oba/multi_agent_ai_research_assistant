package ai.researchworkspace.common.domain;

import java.util.List;

/** One page of a list endpoint: {@code {"items": [...], "nextCursor": "..." | null}} (blueprint Ch.20.1). */
public record Page<T>(List<T> items, String nextCursor) {
    public static final int DEFAULT_LIMIT = 20;
    public static final int MAX_LIMIT = 100;

    public Page {
        items = List.copyOf(items);
    }

    /** Clamps a requested page size into 1..100, defaulting to 20. */
    public static int limit(Integer requested) {
        if (requested == null) {
            return DEFAULT_LIMIT;
        }
        if (requested < 1 || requested > MAX_LIMIT) {
            throw ApiException.badRequest("limit must be between 1 and " + MAX_LIMIT);
        }
        return requested;
    }
}
