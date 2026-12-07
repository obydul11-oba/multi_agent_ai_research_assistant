package ai.researchworkspace.agent.domain;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * An enabled agent at its current published version, as the catalog serves it (blueprint Ch.9.4 "Load").
 * System instructions are deliberately absent: they are never returned by the public API (Ch.20.5).
 */
public record AgentView(
        String agentId,
        String name,
        String description,
        String version,
        UUID versionId,
        List<String> capabilities,
        List<String> taskTypes,
        Map<String, Integer> tools,
        List<Map<String, Object>> prerequisites,
        Map<String, Object> inputSchema) {

    /** Identifier of the output schema a renderer must understand, e.g. {@code literature-review/1} (Ch.9.4). */
    public String outputSchemaId() {
        return agentId + "/" + version.split("\\.", 2)[0];
    }
}
