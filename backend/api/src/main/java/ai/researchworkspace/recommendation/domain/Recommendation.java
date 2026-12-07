package ai.researchworkspace.recommendation.domain;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One ranked card (table {@code recommendations}). */
public record Recommendation(UUID id, UUID requestId, String agentId, UUID agentVersionId, String agentVersion,
                             int rank, BigDecimal score, String matchBand, Map<String, Object> components,
                             String reason, List<Map<String, Object>> missingPrerequisites, String userDecision,
                             Instant decidedAt) {
    public static final String PENDING = "PENDING";
}
