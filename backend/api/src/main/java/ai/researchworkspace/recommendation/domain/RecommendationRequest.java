package ai.researchworkspace.recommendation.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A stored research request (table {@code recommendation_requests}). The {@code intent} column holds the checked
 * intent plus what the engine derived from it: {@code relevance}, {@code intentSummary}, {@code suggestedOrder}.
 */
public record RecommendationRequest(UUID id, UUID projectId, UUID userId, String requestText,
                                    Map<String, Object> intent, String analyzerMode, String scoringVersion,
                                    Instant createdAt) {

    @SuppressWarnings("unchecked")
    public List<String> suggestedOrder() {
        return intent != null && intent.get("suggestedOrder") instanceof List<?> l ? (List<String>) l : List.of();
    }

    public String intentSummary() {
        return intent != null && intent.get("intentSummary") instanceof String s ? s : null;
    }
}
