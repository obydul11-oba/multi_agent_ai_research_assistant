package ai.researchworkspace.agent.domain;

import java.util.Map;
import java.util.Set;

/**
 * The closed vocabulary from {@code contracts/capabilities.yaml} (blueprint Ch.8.1, Ch.9.6, Ch.10.4).
 * Maps are name to human-readable label.
 */
public record Vocabulary(
        Map<String, String> capabilities,
        Map<String, String> taskTypes,
        Map<String, String> prerequisiteTypes,
        Set<String> severities) {

    public Vocabulary {
        capabilities = Map.copyOf(capabilities);
        taskTypes = Map.copyOf(taskTypes);
        prerequisiteTypes = Map.copyOf(prerequisiteTypes);
        severities = Set.copyOf(severities);
    }
}
