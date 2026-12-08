package ai.researchworkspace.agent.domain;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A specific published agent version as the execution manager needs it (blueprint Ch.19.5 ExecutionSpec, Ch.11.11
 * result validation). Unlike {@link AgentView} it is looked up by version id, so a running execution keeps the
 * version it started with even after a newer one is activated.
 */
public record AgentRuntimeVersion(
        String agentId,
        String version,
        UUID versionId,
        String manifestSha256,
        Map<String, Object> inputSchema,
        Map<String, Object> outputSchema,
        Map<String, Object> executionConfig,
        Map<String, Integer> tools,
        List<Map<String, Object>> prerequisites,
        List<String> taskTypes) {

    public String outputSchemaId() {
        return agentId + "/" + version.split("\\.", 2)[0];
    }

    public int intConfig(String key, int fallback) {
        Object v = executionConfig.get(key);
        return v instanceof Number n ? n.intValue() : fallback;
    }

    public int maxAttempts() { return intConfig("max_attempts", 3); }

    public int timeoutSeconds() { return intConfig("timeout_s", 600); }

    public int tokenBudget() { return intConfig("token_budget", 100_000); }

    /** Category of the findings this version proposes: its first task type (Ch.17 {@code research_findings.category}). */
    public String findingCategory() {
        return taskTypes == null || taskTypes.isEmpty() ? "GENERAL" : taskTypes.getFirst();
    }
}
