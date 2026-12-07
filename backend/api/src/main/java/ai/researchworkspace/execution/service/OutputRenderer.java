package ai.researchworkspace.execution.service;

import java.util.List;
import java.util.Map;

/**
 * Plain Markdown rendering of the common {@code AgentOutput} part (summary, claims, limitations), stored as
 * {@code execution_outputs.rendered_markdown} for export and for the conversation. Agent-specific views (matrix,
 * gaps, ...) are rendered by the web client from the payload by schema id (Ch.9.4).
 */
final class OutputRenderer {
    private OutputRenderer() {}

    static String markdown(Map<String, Object> payload) {
        StringBuilder md = new StringBuilder();
        md.append("## Summary\n\n").append(text(payload.get("summary"))).append("\n");
        if (payload.get("claims") instanceof List<?> claims && !claims.isEmpty()) {
            md.append("\n## Claims\n\n");
            for (Object o : claims) {
                if (o instanceof Map<?, ?> c) {
                    int n = c.get("evidence") instanceof List<?> ev ? ev.size() : 0;
                    md.append("- **").append(text(c.get("finding_type"))).append("** ")
                            .append(text(c.get("statement")))
                            .append(n > 0 ? " _(" + n + " source" + (n == 1 ? "" : "s") + ")_" : "")
                            .append("\n");
                }
            }
        }
        if (payload.get("limitations") instanceof List<?> lims && !lims.isEmpty()) {
            md.append("\n## Limitations\n\n");
            lims.forEach(l -> md.append("- ").append(text(l)).append("\n"));
        }
        return md.toString();
    }

    private static String text(Object o) {
        return o == null ? "" : o.toString();
    }
}
