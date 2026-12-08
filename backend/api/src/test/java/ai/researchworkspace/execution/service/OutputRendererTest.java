package ai.researchworkspace.execution.service;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

/** Agent-specific rendering: research gaps (Ch.12.12), questions and hypotheses (Ch.12.6), methodology (Ch.12.7). */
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

    @Test
    void hypothesesAreRenderedAsProposalsWithVariablesAndPlatformChecks() {
        Map<String, Object> h = Map.of("statement", "Field accuracy is lower.",
                "independent_variables", List.of("setting"), "dependent_variables", List.of("accuracy", "time"),
                "control_variables", List.of(), "direction", "NEGATIVE", "null_hypothesis", "No difference.",
                "falsification_test", "Refuted if not lower by 5 percent.", "flags", List.of("COMPOUND"));
        String md = OutputRenderer.markdown(Map.of("summary", "s",
                "questions", List.of(Map.of("question", "How accurate in the field?", "clarity_assessment", "Clear.",
                        "scope_assessment", "Narrow.")),
                "objectives", List.of("Measure accuracy."), "hypotheses", List.of(h)));
        assertThat(md).contains("## Research questions\n\n- How accurate in the field?\n  Clarity: Clear. Scope: Narrow.")
                .contains("## Objectives\n\n- Measure accuracy.")
                .contains("_Proposals to be tested, not findings._")
                .contains("1. Field accuracy is lower.\n   - Independent: setting; dependent: accuracy, time; controls: none")
                .contains("   - Platform checks: COMPOUND");
    }

    @Test
    void methodologyIsRenderedWithAlternativesThreatsAndTheEthicsFlag() {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("summary", "s");
        payload.put("recommended_design", Map.of("approach", "QUANTITATIVE", "design", "Controlled comparison",
                "rationale", "Measures it directly."));
        payload.put("alternatives", List.of(Map.of("approach", "MIXED", "design", "Survey",
                "trade_offs", "Slower.")));
        payload.put("procedure", List.of("Collect", "Label"));
        payload.put("validity_threats", List.of(Map.of("threat", "Label noise", "mitigation", "Two labellers")));
        payload.put("ethics_review_likely", true);
        payload.put("ethics_notes", List.of("Involves farmers."));
        String md = OutputRenderer.markdown(payload);
        assertThat(md).contains("## Recommended design\n\n**Controlled comparison** (QUANTITATIVE)")
                .contains("- **Survey** (MIXED): Slower.")
                .contains("## Procedure\n\n1. Collect\n2. Label")
                .contains("- Label noise: Two labellers")
                .contains("**Ethics approval is likely to be needed.**\n\n- Involves farmers.");
        assertThat(OutputRenderer.markdown(Map.of("summary", "s"))).doesNotContain("## Ethics");
    }
}
