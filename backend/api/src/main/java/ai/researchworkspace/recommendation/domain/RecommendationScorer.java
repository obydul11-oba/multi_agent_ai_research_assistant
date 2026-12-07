package ai.researchworkspace.recommendation.domain;

import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * Deterministic ranking. The score orders candidates; it is not a probability.
 *
 * <p>Blueprint Ch.10.7 ("compiled and run"), unchanged apart from the package: score-v1 is
 * {@code 0.45·C + 0.25·L + 0.15·T + 0.15·R}, gated on {@code C > 0 or L >= 0.66} and {@code score >= 0.30}, at most
 * four, ties broken on agent id. Weights change only through a new scoring version (Ch.10.8).
 */
public final class RecommendationScorer {
    public static final String VERSION = "score-v1";

    public record Candidate(String agentId, Set<String> capabilities, int llmRelevance,
                            double taskTypeMatch, double readiness) {}

    public record Ranked(String agentId, double score, String band,
                         double coverage, double relevance, double taskType, double readiness) {}

    public static List<Ranked> rank(Map<String, Double> required, List<Candidate> candidates) {
        double total = required.values().stream().mapToDouble(Double::doubleValue).sum();
        return candidates.stream()
            .map(c -> {
                double coverage = total == 0 ? 0 : required.entrySet().stream()
                        .filter(e -> c.capabilities().contains(e.getKey()))
                        .mapToDouble(Map.Entry::getValue).sum() / total;
                double relevance = Math.clamp(c.llmRelevance(), 0, 3) / 3.0;
                double score = 0.45 * coverage + 0.25 * relevance
                        + 0.15 * c.taskTypeMatch() + 0.15 * c.readiness();
                String band = score >= 0.70 ? "STRONG" : score >= 0.40 ? "POSSIBLE" : "WEAK";
                return new Ranked(c.agentId(), score, band, coverage, relevance,
                        c.taskTypeMatch(), c.readiness());
            })
            // Gate: readiness alone must never put an unrelated agent on screen.
            .filter(r -> r.coverage() > 0 || r.relevance() >= 0.66)
            .filter(r -> r.score() >= 0.30)
            .sorted(Comparator.comparingDouble(Ranked::score).reversed()
                    .thenComparing(Ranked::agentId))
            .limit(4)
            .toList();
    }

    private RecommendationScorer() {}
}
