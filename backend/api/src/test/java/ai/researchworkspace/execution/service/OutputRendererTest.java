package ai.researchworkspace.execution.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Rendering of Research Gap output (Ch.12.12): label, type, counts, bounded coverage and direction. */
class OutputRendererTest {
    @Test
    void gapsAreRenderedWithLabelCoverageAndCounterEvidence() {
        Map<String, Object> gap = Map.of("title", "Field evaluation", "gap_type", "EVALUATION",
                "label", "SPECULATIVE", "description", "Only greenhouse images were used.",
                "supporting", List.of(Map.of("chunk_id", "c1", "quote", "only tested on greenhouse images")),
                "counter_evidence", List.of(Map.of("chunk_id", "c2", "quote", "field trials already evaluated it")),
                "coverage", "Not found among the 3 sources examined. No external search was run.",
                "suggested_direction", "Test on field data.");
        String md = OutputRenderer.markdown(Map.of("summary", "Two gaps.", "gaps", List.of(gap)));
        assertThat(md).contains("## Research gaps")
                .contains("- **Field evaluation** (SPECULATIVE, EVALUATION) _(1 supporting quote)_ "
                        + "_(1 counter-evidence)_")
                .contains("_Not found among the 3 sources examined. No external search was run._")
                .contains("Suggested direction: Test on field data.");
    }
}
