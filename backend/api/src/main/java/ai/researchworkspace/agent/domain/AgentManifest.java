package ai.researchworkspace.agent.domain;

import java.util.List;
import java.util.Map;

/**
 * One agent version as published by CI (blueprint Ch.9.2 definition model; POST /internal/v1/admin/agent-manifests).
 * {@code model}, {@code execution} and {@code prerequisites} are stored as the Python runtime wrote them
 * (snake_case keys), because the runtime reads them back in the ExecutionSpec.
 */
public record AgentManifest(
        String id,
        String version,
        String name,
        String description,
        String role,
        String instructions,
        List<String> capabilities,
        List<String> taskTypes,
        Map<String, Integer> tools,
        Map<String, Object> model,
        Map<String, Object> execution,
        List<Map<String, Object>> prerequisites,
        Map<String, Object> inputSchema,
        Map<String, Object> outputSchema,
        String manifestSha256) {

    public static final String ID_PATTERN = "^[a-z][a-z0-9-]{2,63}$";
    public static final String VERSION_PATTERN = "^\\d+\\.\\d+\\.\\d+$";
    public static final String SHA256_PATTERN = "^[0-9a-f]{64}$";

    public enum Outcome { CREATED, UNCHANGED }

    public record Result(String id, String version, Outcome outcome) {}
}
