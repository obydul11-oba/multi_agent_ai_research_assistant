package ai.researchworkspace.recommendation.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.recommendation.domain.Recommendation;
import ai.researchworkspace.recommendation.domain.RecommendationLimits;
import ai.researchworkspace.recommendation.domain.RecommendationRequest;
import ai.researchworkspace.recommendation.service.RecommendationService;
import ai.researchworkspace.recommendation.service.RecommendationService.Details;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * Recommendations API (blueprint Ch.20.6, Ch.10.6). Recommending executes nothing; selecting is recorded when an
 * execution cites the recommendation. The score itself is not returned: the UI shows the band and the reasons,
 * never a percentage (Ch.10.3).
 */
@RestController
class RecommendationController {

    record CreateRecommendationRequest(
            @NotBlank @Size(min = RecommendationLimits.TEXT_MIN, max = RecommendationLimits.TEXT_MAX)
            String requestText) {}

    record RecommendationView(UUID recommendationId, int rank, String agentId, String agentVersion, String matchBand,
                              String reason, Map<String, Object> components,
                              List<Map<String, Object>> missingPrerequisites, String userDecision) {
        static RecommendationView of(Recommendation r) {
            return new RecommendationView(r.id(), r.rank(), r.agentId(), r.agentVersion(), r.matchBand(), r.reason(),
                    r.components(), r.missingPrerequisites(), r.userDecision());
        }
    }

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record RecommendationResponse(UUID requestId, String requestText, String analyzerMode, String scoringVersion,
                                  String intentSummary, Map<String, Object> intent, List<String> ambiguities,
                                  List<RecommendationView> recommendations, List<String> suggestedOrder,
                                  Instant createdAt) {

        /** 201 body (Ch.10.6). */
        static RecommendationResponse created(Details d) {
            RecommendationRequest r = d.request();
            return new RecommendationResponse(r.id(), null, r.analyzerMode(), r.scoringVersion(), r.intentSummary(),
                    null, ambiguities(r), views(d), r.suggestedOrder(), null);
        }

        /** GET body: the stored request with intent and items (Ch.20.6). */
        static RecommendationResponse full(Details d) {
            RecommendationRequest r = d.request();
            Map<String, Object> intent = new LinkedHashMap<>(r.intent() == null ? Map.of() : r.intent());
            intent.remove("intentSummary");
            intent.remove("suggestedOrder");
            return new RecommendationResponse(r.id(), r.requestText(), r.analyzerMode(), r.scoringVersion(),
                    r.intentSummary(), intent, ambiguities(r), views(d), r.suggestedOrder(), r.createdAt());
        }

        private static List<RecommendationView> views(Details d) {
            return d.items().stream().map(RecommendationView::of).toList();
        }

        @SuppressWarnings("unchecked")
        private static List<String> ambiguities(RecommendationRequest r) {
            return r.intent() != null && r.intent().get("ambiguities") instanceof List<?> l
                    ? (List<String>) l : List.of();
        }
    }

    private final RecommendationService recommendations;

    RecommendationController(RecommendationService recommendations) {
        this.recommendations = recommendations;
    }

    @PostMapping("/api/v1/projects/{projectId}/recommendations")
    ResponseEntity<RecommendationResponse> create(@AuthenticationPrincipal AuthenticatedUser user,
                                                  @PathVariable UUID projectId,
                                                  @Valid @RequestBody CreateRecommendationRequest body) {
        Details d = recommendations.create(user.id(), projectId, body.requestText());
        return ResponseEntity.created(URI.create("/api/v1/projects/" + projectId + "/recommendations/"
                + d.request().id())).body(RecommendationResponse.created(d));
    }

    @GetMapping("/api/v1/projects/{projectId}/recommendations/{requestId}")
    RecommendationResponse get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                               @PathVariable UUID requestId) {
        return RecommendationResponse.full(recommendations.get(user.id(), projectId, requestId));
    }

    @PostMapping("/api/v1/projects/{projectId}/recommendations/{requestId}/items/{recommendationId}/dismiss")
    ResponseEntity<Void> dismiss(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                 @PathVariable UUID requestId, @PathVariable UUID recommendationId) {
        recommendations.dismiss(user.id(), projectId, requestId, recommendationId);
        return ResponseEntity.noContent().build();
    }
}
