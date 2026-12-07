package ai.researchworkspace.agent.domain;

import static org.assertj.core.api.Assertions.assertThat;

import ai.researchworkspace.agent.domain.Prerequisites.ProjectFacts;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PrerequisitesTest {
    static final List<Map<String, Object>> LR = List.of(
            Map.of("type", "READY_DOCUMENTS", "minimum", 2, "severity", "REQUIRED", "capability", "literature.compare"),
            Map.of("type", "READY_DOCUMENTS", "minimum", 1, "severity", "REQUIRED"));

    @Test
    void unconditionalRequiredPrerequisitesBlock() {
        assertThat(Prerequisites.blocking(LR, new ProjectFacts(0, 0, true, 0)))
                .extracting(Prerequisites.Missing::minimum).containsExactly(1);
        assertThat(Prerequisites.blocking(LR, new ProjectFacts(1, 0, true, 0))).isEmpty();
        // The capability-specific one is still reported as missing, for the recommendation engine.
        assertThat(Prerequisites.missing(LR, new ProjectFacts(1, 0, true, 0)))
                .extracting(Prerequisites.Missing::capability).containsExactly("literature.compare");
    }

    @Test
    void anyOfAlternativesAndOtherTypes() {
        var gap = List.<Map<String, Object>>of(Map.of("type", "APPROVED_FINDINGS", "minimum", 5,
                "severity", "REQUIRED", "anyOf", List.of(Map.of("type", "READY_DOCUMENTS", "minimum", 5))));
        assertThat(Prerequisites.blocking(gap, new ProjectFacts(4, 4, false, 0))).hasSize(1);
        assertThat(Prerequisites.blocking(gap, new ProjectFacts(5, 0, false, 0))).isEmpty();
        assertThat(Prerequisites.blocking(gap, new ProjectFacts(0, 5, false, 0))).isEmpty();
        var topic = List.<Map<String, Object>>of(Map.of("type", "RESEARCH_TOPIC", "severity", "RECOMMENDED"));
        assertThat(Prerequisites.blocking(topic, new ProjectFacts(0, 0, false, 0))).isEmpty();
        assertThat(Prerequisites.missing(topic, new ProjectFacts(0, 0, false, 0))).hasSize(1);
    }
}
