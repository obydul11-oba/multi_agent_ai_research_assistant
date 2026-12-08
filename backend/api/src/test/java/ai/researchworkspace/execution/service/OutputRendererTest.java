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

    @Test
    void datasetsAreRenderedWithCopiedLicencesAndConstraintNotes() {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("summary", "s");
        payload.put("comparison", "Z is better.");
        payload.put("datasets", List.of(Map.of("name", "Rice | leaves", "repository", "zenodo", "identifier", "10.1/z",
                "url", "https://zenodo.org/records/1", "licence", "cc-by-4.0", "access_conditions", "open",
                "size", "2 GB", "modality", "image", "suitability", "Field photos.",
                "constraint_notes", List.of("Licence fits."))));
        String md = OutputRenderer.markdown(payload);
        assertThat(md).contains("not legal advice")
                .contains("| [Rice \\| leaves](https://zenodo.org/records/1) | zenodo: 10.1/z | cc-by-4.0 | open | 2 GB | image |")
                .contains("**Rice | leaves**: Field photos.\n- Licence fits.")
                .contains("## Comparison\n\nZ is better.");
    }

    @Test
    void statisticsAreRenderedWithAssumptionsToolResultsAndNotes() {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("summary", "s");
        payload.put("test_recommendation", Map.of("test", "Welch t-test", "rationale", "Two groups.",
                "assumptions", List.of(Map.of("assumption", "Normality", "status", "MET", "evidence", "c2")),
                "alternatives", List.of("Mann-Whitney U")));
        payload.put("computed_results", List.of(Map.of("function", "welch_t_test", "tool_call_id", "c1",
                "result", Map.of("p_value", 0.001), "warnings", List.of("small groups"))));
        payload.put("interpretation", "B yields more.");
        payload.put("multiple_comparisons_note", "2 tests.");
        payload.put("chart_spec", Map.of("title", "Mean yield"));
        String md = OutputRenderer.markdown(payload);
        assertThat(md).contains("**Welch t-test**: Two groups.")
                .contains("| Normality | MET | c2 |")
                .contains("- **welch_t_test** (c1): `{p_value=0.001}`\n  Warnings: small groups")
                .contains("## Interpretation\n\nB yields more.")
                .contains("_Multiple comparisons: 2 tests._")
                .contains("(Mean yield)");
        assertThat(OutputRenderer.markdown(Map.of("summary", "s"))).doesNotContain("## Recommended test")
                .doesNotContain("## Datasets");
    }

    @Test
    void writingIsRenderedWithDisclosureNeedsSourceCitationsAndReferences() {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("summary", "s");
        payload.put("disclosure", "You are responsible for disclosure.");
        payload.put("text", "Blast lowers yields [S1]. Most rice is grown in Asia [needs source].");
        payload.put("change_rationale", List.of("Joined sentences."));
        payload.put("needs_source", List.of("Most rice is grown in Asia [needs source]."));
        payload.put("citation_map", List.of(Map.of("marker", "[S1]", "label", "Silva et al. (2021) Rice | blast")));
        payload.put("references", List.of("[S1] Silva, A. (2021). Rice blast."));
        payload.put("preservation_notes", List.of("Numbers in your draft that the revision does not contain: 38."));
        String md = OutputRenderer.markdown(payload);
        assertThat(md).contains("> You are responsible for disclosure.")
                .contains("## Text\n\nBlast lowers yields [S1]. Most rice is grown in Asia [needs source].")
                .contains("## Needs a source\n\n- Most rice is grown in Asia [needs source].")
                .contains("| [S1] | Silva et al. (2021) Rice \\| blast |")
                .contains("## References\n\n- [S1] Silva, A. (2021). Rice blast.")
                .contains("## Meaning check");
        assertThat(OutputRenderer.markdown(Map.of("summary", "s", "text", "x"))).doesNotContain("## Text");
    }

    @Test
    void reviewIsRenderedWithLocatedIssuesUnsupportedClaimsAndCitationChecks() {
        Map<String, Object> payload = new java.util.LinkedHashMap<>();
        payload.put("summary", "s");
        payload.put("strengths", List.of("Clear aims."));
        payload.put("issues", List.of(Map.of("severity", "MAJOR", "category", "EVIDENCE",
                "location", Map.of("page", 3, "section", "Results", "quote", "Yields rose by 40%."),
                "explanation", "No data.", "suggestion", "Add the table.", "flags", List.of("HARSH_WORDING"))));
        payload.put("unsupported_claims", List.of(Map.of("quote", "Blast is everywhere.", "page", 2,
                "reason", "No source.")));
        payload.put("citation_checks", List.of(Map.of("reference", "Smith 2019", "doi", "10.1/x",
                "status", "NOT_FOUND", "checked_by", "PLATFORM")));
        String md = OutputRenderer.markdown(payload);
        assertThat(md).contains("## Strengths\n\n- Clear aims.")
                .contains("1. **MAJOR** (evidence) at p. 3, Results: No data.\n   > Yields rose by 40%.\n"
                        + "   - Suggestion: Add the table.\n   - Platform checks: HARSH_WORDING")
                .contains("- \"Blast is everywhere.\" (p. 2): No source.")
                .contains("| Smith 2019 | 10.1/x | NOT_FOUND | PLATFORM |");
        assertThat(OutputRenderer.markdown(Map.of("summary", "s"))).doesNotContain("## Issues");
    }
}
