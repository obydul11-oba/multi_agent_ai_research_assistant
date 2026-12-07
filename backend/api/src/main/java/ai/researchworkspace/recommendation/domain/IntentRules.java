package ai.researchworkspace.recommendation.domain;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * The rules fallback of the Intent Analyzer (blueprint Ch.8.1 "keyword and phrase mapping to capabilities"), read
 * from {@code contracts/intent-rules.yaml}. The runtime's fake provider applies the same file the same way
 * ({@code agent_runtime/intent/rules.py}). A pattern matches as a whole word or phrase; a trailing {@code *} matches
 * any word starting with it. The rule matched earliest gives the primary intent (ties: file order); capabilities of
 * the primary rule weigh 1.0, those of the others 0.5.
 */
public final class IntentRules {
    public static final double PRIMARY_WEIGHT = 1.0;
    public static final double SECONDARY_WEIGHT = 0.5;

    public record Rule(String taskType, List<String> capabilities, List<Pattern> patterns) {}

    /** What the rules read in a request. {@code primary} is null when nothing matched. */
    public record Result(String primary, List<String> secondary, Map<String, Double> capabilities) {
        public boolean matched() { return primary != null; }
    }

    private final List<Rule> rules;

    public IntentRules(List<Rule> rules) {
        this.rules = List.copyOf(rules);
    }

    /** From the YAML structure ({@code rules: [{task_type, capabilities, patterns}]}). */
    @SuppressWarnings("unchecked")
    public static IntentRules of(Map<String, Object> raw) {
        List<Rule> rules = new ArrayList<>();
        for (Object o : (List<Object>) raw.get("rules")) {
            Map<String, Object> r = (Map<String, Object>) o;
            rules.add(new Rule(String.valueOf(r.get("task_type")),
                    ((List<Object>) r.get("capabilities")).stream().map(String::valueOf).toList(),
                    ((List<Object>) r.get("patterns")).stream().map(p -> compile(String.valueOf(p))).toList()));
        }
        return new IntentRules(rules);
    }

    public List<Rule> rules() { return rules; }

    static Pattern compile(String pattern) {
        String p = pattern.strip().toLowerCase(Locale.ROOT);
        boolean prefix = p.endsWith("*");
        String body = Arrays.stream(p.replaceAll("\\*+$", "").split("\\s+"))
                .map(Pattern::quote).collect(Collectors.joining("\\s+"));
        return Pattern.compile("(?<![a-z0-9])" + body + (prefix ? "[a-z0-9-]*" : "(?![a-z0-9])"));
    }

    public Result analyse(String text) {
        String lowered = text == null ? "" : text.toLowerCase(Locale.ROOT);
        record Hit(int position, int index, Rule rule) {}
        List<Hit> hits = new ArrayList<>();
        for (int i = 0; i < rules.size(); i++) {
            int first = Integer.MAX_VALUE;
            for (Pattern p : rules.get(i).patterns()) {
                Matcher m = p.matcher(lowered);
                if (m.find()) {
                    first = Math.min(first, m.start());
                }
            }
            if (first != Integer.MAX_VALUE) {
                hits.add(new Hit(first, i, rules.get(i)));
            }
        }
        hits.sort(Comparator.comparingInt(Hit::position).thenComparingInt(Hit::index));
        List<String> taskTypes = new ArrayList<>();
        Map<String, Double> weights = new LinkedHashMap<>();
        for (int rank = 0; rank < hits.size(); rank++) {
            Rule rule = hits.get(rank).rule();
            if (!taskTypes.contains(rule.taskType())) {
                taskTypes.add(rule.taskType());
            }
            double w = rank == 0 ? PRIMARY_WEIGHT : SECONDARY_WEIGHT;
            for (String c : rule.capabilities()) {
                weights.merge(c, w, Math::max);
            }
        }
        return new Result(taskTypes.isEmpty() ? null : taskTypes.getFirst(),
                taskTypes.size() > 1 ? List.copyOf(taskTypes.subList(1, taskTypes.size())) : List.of(), weights);
    }
}
