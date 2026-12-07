package ai.researchworkspace.recommendation.domain;

import ai.researchworkspace.agent.domain.AgentView;
import ai.researchworkspace.agent.domain.Prerequisites;
import ai.researchworkspace.agent.domain.Vocabulary;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * Steps 5 of Workflow B (Ch.27.2): filter, score, check prerequisites and explain (Ch.10.3-10.5). Pure and
 * deterministic: the same intent, agents and project facts always give the same plan.
 */
public final class RecommendationPlanner {

    /** One card: the agent, its rank and score terms, the explanation, and its unmet prerequisites. */
    public record Planned(AgentView agent, int rank, RecommendationScorer.Ranked ranked, String reason,
                          List<Map<String, Object>> missingPrerequisites) {

        public Map<String, Object> components() {
            Map<String, Object> c = new LinkedHashMap<>();
            c.put("coverage", round(ranked.coverage()));
            c.put("relevance", round(ranked.relevance()));
            c.put("taskType", round(ranked.taskType()));
            c.put("readiness", round(ranked.readiness()));
            return c;
        }
    }

    public record Plan(List<Planned> items, List<String> suggestedOrder, String intentSummary) {}

    /** UI action offered for each prerequisite type (Ch.10.4). */
    static final Map<String, String> ACTIONS = Map.of(
            "READY_DOCUMENTS", "UPLOAD_DOCUMENTS",
            "APPROVED_FINDINGS", "REVIEW_FINDINGS",
            "RESEARCH_TOPIC", "EDIT_PROJECT",
            "DATA_FILE", "UPLOAD_DATA");

    private RecommendationPlanner() {}

    public static Plan plan(AnalyzedIntent intent, List<AgentView> agents, Prerequisites.ProjectFacts facts,
                            Vocabulary vocab) {
        Map<String, AgentView> byId = new LinkedHashMap<>();
        Map<String, List<Prerequisites.Missing>> missing = new LinkedHashMap<>();
        List<RecommendationScorer.Candidate> candidates = new ArrayList<>();
        for (AgentView a : agents) {
            byId.put(a.agentId(), a);
            List<Prerequisites.Missing> m = applicableMissing(a, intent.required(), facts);
            missing.put(a.agentId(), m);
            candidates.add(new RecommendationScorer.Candidate(a.agentId(), new HashSet<>(a.capabilities()),
                    intent.relevanceOf(a.agentId()), taskType(a, intent), readiness(m)));
        }
        List<RecommendationScorer.Ranked> ranked = intent.inScope()
                ? RecommendationScorer.rank(intent.required(), candidates) : List.of();
        List<Planned> items = new ArrayList<>();
        for (int i = 0; i < ranked.size(); i++) {
            RecommendationScorer.Ranked r = ranked.get(i);
            AgentView a = byId.get(r.agentId());
            List<Prerequisites.Missing> m = missing.get(r.agentId());
            items.add(new Planned(a, i + 1, r,
                    reason(a, r, intent, m, facts, vocab), m.stream().map(x -> describe(x, facts)).toList()));
        }
        return new Plan(items, suggestedOrder(items, intent.dependencies()), summary(intent, vocab));
    }

    /** Prerequisites not met that apply to this request: unconditional ones, or tied to a requested capability. */
    static List<Prerequisites.Missing> applicableMissing(AgentView a, Map<String, Double> required,
                                                         Prerequisites.ProjectFacts facts) {
        return Prerequisites.missing(a.prerequisites(), facts).stream()
                .filter(m -> m.capability() == null || required.containsKey(m.capability()))
                .toList();
    }

    /** T: 1 primary intent, 0.5 secondary intent only, 0 none (Ch.10.3). */
    static double taskType(AgentView a, AnalyzedIntent intent) {
        if (intent.primary() != null && a.taskTypes().contains(intent.primary())) {
            return 1.0;
        }
        return intent.secondary().stream().anyMatch(a.taskTypes()::contains) ? 0.5 : 0.0;
    }

    /** R: 1 all met, 0.5 a recommended one missing, 0 a required one missing (Ch.10.3). */
    static double readiness(List<Prerequisites.Missing> missing) {
        if (missing.stream().anyMatch(m -> "REQUIRED".equals(m.severity()))) {
            return 0.0;
        }
        return missing.isEmpty() ? 1.0 : 0.5;
    }

    static Map<String, Object> describe(Prerequisites.Missing m, Prerequisites.ProjectFacts facts) {
        Map<String, Object> out = new LinkedHashMap<>();
        out.put("type", m.type());
        out.put("required", m.minimum());
        out.put("present", present(m.type(), facts));
        out.put("severity", m.severity());
        out.put("action", ACTIONS.getOrDefault(m.type(), "NONE"));
        if (m.note() != null) {
            out.put("note", m.note());
        }
        return out;
    }

    static long present(String type, Prerequisites.ProjectFacts f) {
        return switch (type) {
            case "READY_DOCUMENTS" -> f.readyDocuments();
            case "APPROVED_FINDINGS" -> f.approvedFindings();
            case "RESEARCH_TOPIC" -> f.researchTopicSet() ? 1 : 0;
            case "DATA_FILE" -> f.dataFiles();
            default -> 0;
        };
    }

    /**
     * Ch.10.5: a template built from the score terms, then the analyzer's rationale, unless the rationale mentions a
     * capability the agent lacks (then the template alone).
     */
    static String reason(AgentView a, RecommendationScorer.Ranked r, AnalyzedIntent intent,
                         List<Prerequisites.Missing> missing, Prerequisites.ProjectFacts facts, Vocabulary vocab) {
        List<String> covered = intent.required().keySet().stream().filter(a.capabilities()::contains)
                .map(c -> lowerFirst(vocab.capabilities().getOrDefault(c, c))).toList();
        StringBuilder s = new StringBuilder();
        if (covered.isEmpty()) {
            s.append("Rated relevant to your request.");
        } else {
            s.append("Can ").append(joinAnd(covered)).append(", which covers ").append(portion(r.coverage()))
                    .append(" of your request.");
        }
        String readiness = readinessSentence(a, missing, facts);
        if (readiness != null) {
            s.append(' ').append(readiness);
        }
        String rationale = intent.rationales().get(a.agentId());
        if (rationale != null && !mentionsMissingCapability(rationale, a, vocab)) {
            s.append(' ').append(rationale);
        }
        return s.toString();
    }

    static String readinessSentence(AgentView a, List<Prerequisites.Missing> missing, Prerequisites.ProjectFacts f) {
        for (Prerequisites.Missing m : missing) {
            if ("REQUIRED".equals(m.severity())) {
                return "Cannot start yet: " + need(m, f) + ".";
            }
        }
        if (!missing.isEmpty()) {
            Prerequisites.Missing m = missing.getFirst();
            return m.note() != null ? m.note() : "Works better with " + need(m, f).replaceFirst("^needs ", "") + ".";
        }
        boolean usesDocuments = a.prerequisites().stream().anyMatch(p -> "READY_DOCUMENTS".equals(p.get("type")));
        if (usesDocuments) {
            long n = f.readyDocuments();
            return n == 1 ? "1 document is ready." : n + " documents are ready.";
        }
        return null;
    }

    static String need(Prerequisites.Missing m, Prerequisites.ProjectFacts f) {
        return switch (m.type()) {
            case "READY_DOCUMENTS" -> "needs at least " + m.minimum() + " ready document"
                    + (m.minimum() == 1 ? "" : "s") + " (" + f.readyDocuments() + " now)";
            case "APPROVED_FINDINGS" -> "needs at least " + m.minimum() + " approved finding"
                    + (m.minimum() == 1 ? "" : "s") + " (" + f.approvedFindings() + " now)";
            case "RESEARCH_TOPIC" -> "needs a research topic on the project";
            case "DATA_FILE" -> "needs an uploaded data file";
            default -> "needs " + m.type();
        };
    }

    static boolean mentionsMissingCapability(String rationale, AgentView a, Vocabulary vocab) {
        String text = rationale.toLowerCase(Locale.ROOT);
        Set<String> has = new HashSet<>(a.capabilities());
        return vocab.capabilities().entrySet().stream().filter(e -> !has.contains(e.getKey()))
                .anyMatch(e -> text.contains(e.getKey().toLowerCase(Locale.ROOT))
                        || text.contains(e.getValue().toLowerCase(Locale.ROOT)));
    }

    /** Ranked order, then each dependency moves the agent providing "needs" ahead of the one providing "before". */
    static List<String> suggestedOrder(List<Planned> items, List<AnalyzedIntent.Dependency> deps) {
        List<String> order = new ArrayList<>(items.stream().map(p -> p.agent().agentId()).toList());
        for (AnalyzedIntent.Dependency d : deps) {
            String provider = first(items, d.needs(), null);
            String dependent = first(items, d.before(), d.needs());
            if (provider != null && dependent != null && order.indexOf(provider) > order.indexOf(dependent)) {
                order.remove(provider);
                order.add(order.indexOf(dependent), provider);
            }
        }
        return order;
    }

    private static String first(List<Planned> items, String capability, String without) {
        return items.stream().map(Planned::agent)
                .filter(a -> a.capabilities().contains(capability)
                        && (without == null || !a.capabilities().contains(without)))
                .map(AgentView::agentId).findFirst().orElse(null);
    }

    /** "Compare studies, then find what is missing in the literature" from the task-type labels. */
    static String summary(AnalyzedIntent intent, Vocabulary vocab) {
        List<String> labels = new ArrayList<>();
        if (intent.primary() != null) {
            labels.add(vocab.taskTypes().getOrDefault(intent.primary(), intent.primary()));
        }
        intent.secondary().forEach(t -> labels.add(lowerFirst(vocab.taskTypes().getOrDefault(t, t))));
        return labels.isEmpty() ? "No research task recognised" : String.join(", then ", labels);
    }

    private static String portion(double coverage) {
        if (coverage >= 0.999) {
            return "all";
        }
        return coverage >= 0.6 ? "most" : coverage >= 0.3 ? "part" : "a small part";
    }

    private static String joinAnd(List<String> parts) {
        if (parts.size() == 1) {
            return parts.getFirst();
        }
        return parts.subList(0, parts.size() - 1).stream().collect(Collectors.joining(", "))
                + " and " + parts.getLast();
    }

    private static String lowerFirst(String s) {
        return s.isEmpty() ? s : Character.toLowerCase(s.charAt(0)) + s.substring(1);
    }

    static double round(double v) {
        return Math.round(v * 10000.0) / 10000.0;
    }
}
