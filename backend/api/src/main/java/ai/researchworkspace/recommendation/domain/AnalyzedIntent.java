package ai.researchworkspace.recommendation.domain;

import ai.researchworkspace.agent.domain.IntentCall;
import ai.researchworkspace.agent.domain.Vocabulary;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * A request's intent as the engine uses it, from the analyzer (mode LLM) or the rules (RULES_FALLBACK).
 *
 * <p>The Core does not trust the analyzer's names: every capability, task type and agent id is checked again
 * against the vocabulary and the candidate agents, relevance is clamped to 0-3, and texts are cut to plain short
 * strings (Ch.8.1 "unknown values are discarded", Ch.10.5 "limited to 300 characters, plain text").
 */
public record AnalyzedIntent(
        String mode,
        Map<String, Object> intent,
        String primary,
        List<String> secondary,
        Map<String, Double> required,
        List<Dependency> dependencies,
        boolean inScope,
        String outOfScopeReason,
        List<String> ambiguities,
        Map<String, Integer> relevance,
        Map<String, String> rationales) {

    public static final String LLM = "LLM";
    public static final String RULES_FALLBACK = "RULES_FALLBACK";
    public static final int TEXT_MAX = 300;
    static final int LIST_MAX = 10;

    public record Dependency(String before, String needs) {}

    /** From the rules: no relevance ratings (L = 0) and never out of scope; an empty match recommends nothing. */
    public static AnalyzedIntent fromRules(IntentRules.Result r) {
        Map<String, Object> intent = new LinkedHashMap<>();
        intent.put("domain", null);
        intent.put("userIntent", r.primary());
        intent.put("secondaryIntents", r.secondary());
        intent.put("requiredCapabilities", weights(r.capabilities()));
        intent.put("dependencies", List.of());
        intent.put("ambiguities", List.of());
        intent.put("inScope", true);
        return new AnalyzedIntent(RULES_FALLBACK, intent, r.primary(), r.secondary(), r.capabilities(), List.of(),
                true, null, List.of(), Map.of(), Map.of());
    }

    /** From the runtime's answer, restricted to the vocabulary and to {@code agentIds}. */
    public static AnalyzedIntent fromAnalyzer(IntentCall.Response res, Vocabulary vocab, Set<String> agentIds) {
        Map<String, Object> raw = res.intent() == null ? Map.of() : res.intent();
        Map<String, Double> required = new LinkedHashMap<>();
        for (Object o : list(raw.get("requiredCapabilities"))) {
            if (o instanceof Map<?, ?> m && m.get("capability") instanceof String c && vocab.capabilities().containsKey(c)
                    && m.get("weight") instanceof Number w && w.doubleValue() > 0) {
                required.merge(c, Math.min(w.doubleValue(), 1.0), Math::max);
            }
        }
        LinkedHashSet<String> intents = new LinkedHashSet<>();
        if (raw.get("userIntent") instanceof String t && vocab.taskTypes().containsKey(t)) {
            intents.add(t);
        }
        for (Object o : list(raw.get("secondaryIntents"))) {
            if (o instanceof String t && vocab.taskTypes().containsKey(t)) {
                intents.add(t);
            }
        }
        List<String> ordered = new ArrayList<>(intents);
        String primary = ordered.isEmpty() ? null : ordered.getFirst();
        List<String> secondary = ordered.size() > 1 ? List.copyOf(ordered.subList(1, ordered.size())) : List.of();
        List<Dependency> deps = new ArrayList<>();
        for (Object o : list(raw.get("dependencies"))) {
            if (deps.size() < LIST_MAX && o instanceof Map<?, ?> m && m.get("before") instanceof String b
                    && m.get("needs") instanceof String n && vocab.capabilities().containsKey(b)
                    && vocab.capabilities().containsKey(n)) {
                deps.add(new Dependency(b, n));
            }
        }
        boolean inScope = !(raw.get("inScope") instanceof Boolean b) || b;
        String reason = inScope ? null : plain(raw.get("outOfScopeReason"));
        if (!inScope) {
            required.clear();
        }
        List<String> ambiguities = texts(raw.get("ambiguities"), 5);

        Map<String, Integer> relevance = new TreeMap<>();
        agentIds.forEach(id -> relevance.put(id, 0));
        if (res.relevance() != null && inScope) {
            res.relevance().forEach((id, v) -> {
                if (agentIds.contains(id) && v != null) {
                    relevance.put(id, Math.clamp(v, 0, 3));
                }
            });
        }
        Map<String, String> rationales = new TreeMap<>();
        if (res.rationales() != null) {
            res.rationales().forEach((id, v) -> {
                String t = plain(v);
                if (agentIds.contains(id) && t != null) {
                    rationales.put(id, t);
                }
            });
        }

        Map<String, Object> intent = new LinkedHashMap<>();
        intent.put("domain", plain(raw.get("domain")));
        intent.put("userIntent", primary);
        intent.put("secondaryIntents", secondary);
        intent.put("tasks", texts(raw.get("tasks"), LIST_MAX));
        intent.put("requiredCapabilities", weights(required));
        intent.put("projectContextUsed", texts(raw.get("projectContextUsed"), LIST_MAX));
        intent.put("requiredDocuments", requiredDocuments(raw.get("requiredDocuments")));
        intent.put("dependencies", deps.stream().map(d -> Map.of("before", d.before(), "needs", d.needs())).toList());
        intent.put("expectedOutput", plain(raw.get("expectedOutput")));
        intent.put("ambiguities", ambiguities);
        intent.put("inScope", inScope);
        intent.put("outOfScopeReason", reason);
        return new AnalyzedIntent(LLM, intent, primary, secondary, required, deps, inScope, reason, ambiguities,
                relevance, rationales);
    }

    public int relevanceOf(String agentId) {
        return relevance.getOrDefault(agentId, 0);
    }

    /** One line of plain text, no markup, at most {@link #TEXT_MAX} characters; null if empty. */
    public static String plain(Object value) {
        if (!(value instanceof String s)) {
            return null;
        }
        String clean = s.replaceAll("[\\p{Cntrl}]", " ").replaceAll("[`*_#<>\\[\\]]", "")
                .replaceAll("\\s+", " ").strip();
        if (clean.isEmpty()) {
            return null;
        }
        return clean.length() <= TEXT_MAX ? clean : clean.substring(0, TEXT_MAX - 1).strip() + "…";
    }

    private static List<Map<String, Object>> weights(Map<String, Double> w) {
        return w.entrySet().stream().map(e -> Map.<String, Object>of("capability", e.getKey(), "weight", e.getValue()))
                .toList();
    }

    private static Map<String, Object> requiredDocuments(Object o) {
        if (o instanceof Map<?, ?> m && m.get("minimum") instanceof Number n && n.intValue() >= 0) {
            Map<String, Object> out = new LinkedHashMap<>();
            out.put("minimum", n.intValue());
            out.put("kind", plain(m.get("kind")));
            return out;
        }
        return null;
    }

    private static List<String> texts(Object o, int max) {
        return list(o).stream().map(AnalyzedIntent::plain).filter(java.util.Objects::nonNull).limit(max).toList();
    }

    private static List<?> list(Object o) {
        return o instanceof List<?> l ? l : List.of();
    }
}
