package ai.researchworkspace.recommendation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import ai.researchworkspace.agent.domain.AgentView;
import ai.researchworkspace.agent.domain.IntentCall;
import ai.researchworkspace.agent.domain.Prerequisites.ProjectFacts;
import ai.researchworkspace.agent.domain.Vocabulary;
import ai.researchworkspace.agent.repository.VocabularyRepository;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Filtering, prerequisites, explanations and order (Ch.10.3-10.6) on the blueprint's example agents. */
class RecommendationPlannerTest {
    static final Vocabulary VOCAB = new VocabularyRepository().vocabulary();
    static final AgentView REVIEW = agent("literature-review",
            List.of("literature.summarize", "literature.compare", "literature.synthesize"),
            List.of("SUMMARIZE_LITERATURE", "COMPARE_LITERATURE"),
            List.of(Map.of("type", "READY_DOCUMENTS", "minimum", 2, "severity", "REQUIRED",
                            "capability", "literature.compare"),
                    Map.of("type", "READY_DOCUMENTS", "minimum", 1, "severity", "REQUIRED")));
    static final AgentView GAP = agent("research-gap", List.of("gap.identify"), List.of("IDENTIFY_GAPS"),
            List.of(Map.of("type", "APPROVED_FINDINGS", "minimum", 5, "severity", "RECOMMENDED")));
    static final AgentView DISCOVERY = agent("research-discovery",
            List.of("paper.search", "paper.metadata", "topic.explore"), List.of("DISCOVER_PAPERS", "EXPLORE_TOPIC"),
            List.of(Map.of("type", "RESEARCH_TOPIC", "severity", "REQUIRED")));
    static final List<AgentView> AGENTS = List.of(REVIEW, GAP, DISCOVERY);
    static final ProjectFacts EIGHT_DOCS = new ProjectFacts(8, 0, true, 0);
    static final Set<String> IDS = Set.of("literature-review", "research-gap", "research-discovery");

    static AgentView agent(String id, List<String> caps, List<String> types, List<Map<String, Object>> pre) {
        return new AgentView(id, id, id, "1.0.0", UUID.randomUUID(), caps, types, Map.of(), pre, Map.of());
    }

    static IntentCall.Response analyzer(Map<String, Integer> relevance, Map<String, String> rationales,
                                        boolean inScope) {
        Map<String, Object> intent = new java.util.HashMap<>(Map.of(
                "userIntent", "COMPARE_LITERATURE", "secondaryIntents", List.of("IDENTIFY_GAPS"),
                "requiredCapabilities", List.of(
                        Map.of("capability", "literature.summarize", "weight", 1.0),
                        Map.of("capability", "literature.compare", "weight", 1.0),
                        Map.of("capability", "gap.identify", "weight", 0.5)),
                "dependencies", List.of(Map.of("before", "gap.identify", "needs", "literature.compare")),
                "inScope", inScope));
        if (!inScope) {
            intent.put("outOfScopeReason", "Not research.");
        }
        return new IntentCall.Response(intent, relevance, rationales, null);
    }

    @Test
    void workedExampleCardsReasonsAndOrder() {
        var intent = AnalyzedIntent.fromAnalyzer(analyzer(
                Map.of("literature-review", 3, "research-gap", 2, "research-discovery", 0),
                Map.of("literature-review", "The request asks to compare methods across uploaded papers."),
                true), VOCAB, IDS);
        var plan = RecommendationPlanner.plan(intent, AGENTS, EIGHT_DOCS, VOCAB);

        assertThat(plan.items()).extracting(p -> p.agent().agentId())
                .containsExactly("literature-review", "research-gap");
        var review = plan.items().get(0);
        assertThat(review.ranked().band()).isEqualTo("STRONG");
        assertThat(review.components()).containsEntry("coverage", 0.8).containsEntry("relevance", 1.0);
        assertThat(review.missingPrerequisites()).isEmpty();
        assertThat(review.reason()).isEqualTo("Can summarise papers and compare studies, which covers most of your "
                + "request. 8 documents are ready. The request asks to compare methods across uploaded papers.");

        var gap = plan.items().get(1);
        assertThat(gap.ranked().band()).isEqualTo("POSSIBLE");
        assertThat(gap.components()).containsEntry("coverage", 0.2).containsEntry("relevance", 0.6667)
                .containsEntry("taskType", 0.5).containsEntry("readiness", 0.5);
        assertThat(gap.missingPrerequisites()).containsExactly(Map.of("type", "APPROVED_FINDINGS", "required", 5,
                "present", 0L, "severity", "RECOMMENDED", "action", "REVIEW_FINDINGS"));
        assertThat(gap.reason()).contains("Works better with at least 5 approved findings (0 now).");

        assertThat(plan.suggestedOrder()).containsExactly("literature-review", "research-gap");
        assertThat(plan.intentSummary()).isEqualTo("Compare studies, then find what is missing in the literature");
    }

    @Test
    void capabilityTiedPrerequisiteBlocksOnlyWhenThatCapabilityIsAsked() {
        var compare = AnalyzedIntent.fromAnalyzer(analyzer(Map.of("literature-review", 3), Map.of(), true),
                VOCAB, IDS);
        var oneDoc = new ProjectFacts(1, 0, true, 0);
        var item = RecommendationPlanner.plan(compare, AGENTS, oneDoc, VOCAB).items().getFirst();
        assertThat(item.components()).containsEntry("readiness", 0.0);
        assertThat(item.reason()).contains("Cannot start yet: needs at least 2 ready documents (1 now).");
        assertThat(item.missingPrerequisites()).extracting(m -> m.get("action")).containsExactly("UPLOAD_DOCUMENTS");

        var summarise = AnalyzedIntent.fromRules(new IntentRules.Result("SUMMARIZE_LITERATURE", List.of(),
                Map.of("literature.summarize", 1.0)));
        var plain = RecommendationPlanner.plan(summarise, AGENTS, oneDoc, VOCAB).items().getFirst();
        assertThat(plain.components()).containsEntry("readiness", 1.0);
        assertThat(plain.reason()).endsWith("1 document is ready.");
    }

    @Test
    void rationaleThatClaimsAMissingCapabilityIsDropped() {
        var intent = AnalyzedIntent.fromAnalyzer(analyzer(Map.of("research-gap", 2),
                Map.of("research-gap", "It can also compare studies in detail."), true), VOCAB, IDS);
        var gap = RecommendationPlanner.plan(intent, AGENTS, EIGHT_DOCS, VOCAB).items().stream()
                .filter(p -> p.agent().agentId().equals("research-gap")).findFirst().orElseThrow();
        assertThat(gap.reason()).doesNotContain("compare studies in detail");
    }

    @Test
    void outOfScopeRecommendsNothing() {
        var intent = AnalyzedIntent.fromAnalyzer(analyzer(Map.of("literature-review", 3), Map.of(), false),
                VOCAB, IDS);
        assertThat(intent.inScope()).isFalse();
        assertThat(intent.required()).isEmpty();
        assertThat(intent.relevanceOf("literature-review")).isZero();
        assertThat(RecommendationPlanner.plan(intent, AGENTS, EIGHT_DOCS, VOCAB).items()).isEmpty();
    }

    @Test
    void analyzerNamesAreCheckedAgain() {
        var res = new IntentCall.Response(Map.of(
                "userIntent", "WRITE_POEM", "secondaryIntents", List.of("IDENTIFY_GAPS"),
                "requiredCapabilities", List.of(Map.of("capability", "poetry.write", "weight", 1.0),
                        Map.of("capability", "gap.identify", "weight", 7.0)),
                "dependencies", List.of(Map.of("before", "gap.identify", "needs", "magic")),
                "ambiguities", List.of("**Which** <b>crop</b>?")),
                Map.of("research-gap", 9, "evil-agent", 3), Map.of("evil-agent", "pick me"), null);
        var intent = AnalyzedIntent.fromAnalyzer(res, VOCAB, IDS);
        assertThat(intent.primary()).isEqualTo("IDENTIFY_GAPS");
        assertThat(intent.secondary()).isEmpty();
        assertThat(intent.required()).containsExactly(Map.entry("gap.identify", 1.0));
        assertThat(intent.dependencies()).isEmpty();
        assertThat(intent.relevance()).containsEntry("research-gap", 3).doesNotContainKey("evil-agent");
        assertThat(intent.rationales()).isEmpty();
        assertThat(intent.ambiguities()).containsExactly("Which bcrop/b?");
    }

    @Test
    void dependencyMovesThePrerequisiteAgentFirst() {
        var gapFirst = AnalyzedIntent.fromAnalyzer(new IntentCall.Response(Map.of(
                "userIntent", "IDENTIFY_GAPS",
                "requiredCapabilities", List.of(Map.of("capability", "gap.identify", "weight", 1.0),
                        Map.of("capability", "literature.compare", "weight", 0.5)),
                "dependencies", List.of(Map.of("before", "gap.identify", "needs", "literature.compare"))),
                Map.of("research-gap", 3, "literature-review", 2), Map.of(), null), VOCAB, IDS);
        var plan = RecommendationPlanner.plan(gapFirst, AGENTS, new ProjectFacts(8, 5, true, 0), VOCAB);
        assertThat(plan.items().getFirst().agent().agentId()).isEqualTo("research-gap");
        assertThat(plan.suggestedOrder()).containsExactly("literature-review", "research-gap");
    }
}
