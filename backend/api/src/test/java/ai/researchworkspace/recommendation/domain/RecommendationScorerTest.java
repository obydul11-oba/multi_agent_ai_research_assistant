package ai.researchworkspace.recommendation.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.Test;

/** score-v1 against the blueprint's worked example (Ch.10.3) and its gates. */
class RecommendationScorerTest {
    static final Map<String, Double> REQUIRED = new LinkedHashMap<>(Map.of(
            "literature.summarize", 1.0, "literature.compare", 1.0, "gap.identify", 0.5));

    @Test
    void workedExample() {
        var ranked = RecommendationScorer.rank(REQUIRED, List.of(
                new RecommendationScorer.Candidate("literature-review",
                        Set.of("literature.summarize", "literature.compare", "literature.synthesize"), 3, 1.0, 1.0),
                new RecommendationScorer.Candidate("research-gap", Set.of("gap.identify"), 2, 0.5, 0.5),
                new RecommendationScorer.Candidate("research-discovery", Set.of("paper.search"), 0, 0.0, 1.0)));
        assertThat(ranked).extracting(RecommendationScorer.Ranked::agentId)
                .containsExactly("literature-review", "research-gap");
        assertThat(ranked.get(0).score()).isCloseTo(0.9100, within(1e-4));
        assertThat(ranked.get(0).band()).isEqualTo("STRONG");
        assertThat(ranked.get(0).coverage()).isCloseTo(0.80, within(1e-9));
        assertThat(ranked.get(1).score()).isCloseTo(0.4067, within(1e-4));
        assertThat(ranked.get(1).band()).isEqualTo("POSSIBLE");
    }

    @Test
    void fallbackModeTopsOutAt075() {
        var ranked = RecommendationScorer.rank(Map.of("a.x", 1.0),
                List.of(new RecommendationScorer.Candidate("a", Set.of("a.x"), 0, 1.0, 1.0)));
        assertThat(ranked.getFirst().score()).isCloseTo(0.75, within(1e-9));
        assertThat(ranked.getFirst().band()).isEqualTo("STRONG");
    }

    @Test
    void relevanceAloneMustReachTwoThirdsAndReadinessAloneNeverShows() {
        var ranked = RecommendationScorer.rank(Map.of("a.x", 1.0), List.of(
                new RecommendationScorer.Candidate("rated-2", Set.of(), 2, 1.0, 1.0),     // L 0.667: shown
                new RecommendationScorer.Candidate("rated-1", Set.of(), 1, 1.0, 1.0),     // L 0.333: gated
                new RecommendationScorer.Candidate("ready-only", Set.of(), 0, 0.0, 1.0))); // gated
        assertThat(ranked).extracting(RecommendationScorer.Ranked::agentId).containsExactly("rated-2");
    }

    @Test
    void atMostFourTiesBrokenOnId() {
        var many = List.of("e", "d", "c", "b", "a").stream()
                .map(id -> new RecommendationScorer.Candidate(id, Set.of("a.x"), 3, 1.0, 1.0)).toList();
        assertThat(RecommendationScorer.rank(Map.of("a.x", 1.0), many))
                .extracting(RecommendationScorer.Ranked::agentId).containsExactly("a", "b", "c", "d");
    }
}
