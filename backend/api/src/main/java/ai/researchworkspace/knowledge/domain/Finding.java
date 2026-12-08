package ai.researchworkspace.knowledge.domain;

import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * One row of {@code research_findings} (blueprint Ch.15.6, Ch.24.2): a typed research statement awaiting or past
 * review. {@code version} is the optimistic-lock counter the review endpoints compare.
 */
public record Finding(UUID id, UUID projectId, UUID executionId, UUID createdBy, String findingType, String category,
                      String statement, Map<String, Object> attributes, String reviewStatus, boolean stale,
                      UUID reviewedBy, Instant reviewedAt, String reviewNote, UUID supersedesId, long version,
                      Instant createdAt) {
    public static final String SUPPORTED = "SUPPORTED";
    public static final String INTERPRETATION = "INTERPRETATION";
    public static final String HYPOTHESIS = "HYPOTHESIS";
    public static final String UNVERIFIED = "UNVERIFIED";
    public static final Set<String> TYPES = Set.of(SUPPORTED, INTERPRETATION, HYPOTHESIS, UNVERIFIED);

    public static final String PROPOSED = "PROPOSED";
    public static final String APPROVED = "APPROVED";
    public static final String REJECTED = "REJECTED";
    public static final String SUPERSEDED = "SUPERSEDED";
    public static final Set<String> REVIEW_STATUSES = Set.of(PROPOSED, APPROVED, REJECTED, SUPERSEDED);

    public static final int STATEMENT_MAX = 4_000;
    public static final int NOTE_MAX = 2_000;
}
