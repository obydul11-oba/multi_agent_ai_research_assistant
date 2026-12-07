package ai.researchworkspace.tool.domain;

import java.util.Map;

/**
 * A tool as published by CI (blueprint Ch.16.1 "metadata published to tools by CI, like agents"; data dictionary
 * p.60). {@code enabled} is the catalog default, applied only when the tool is first created: an operator's later
 * enable/disable is never overwritten by a re-publish.
 */
public record ToolManifest(
        String id,
        String name,
        String description,
        String version,
        SideEffect sideEffect,
        Map<String, Object> inputSchema,
        Map<String, Object> outputSchema,
        int timeoutMs,
        int rateLimitPerMin,
        boolean enabled) {

    public enum SideEffect { READ_PROJECT, READ_EXTERNAL, COMPUTE, WRITE_ARTIFACT }

    public enum Outcome { CREATED, UPDATED, UNCHANGED }

    public static final String ID_PATTERN = "^[a-z][a-z0-9_]{2,63}$";
}
