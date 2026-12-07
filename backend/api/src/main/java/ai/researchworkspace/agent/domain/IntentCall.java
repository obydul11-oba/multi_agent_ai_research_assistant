package ai.researchworkspace.agent.domain;

import java.util.List;
import java.util.Map;

/** Bodies of {@code POST /internal/v1/intent/analyze} on the runtime (blueprint Ch.8.1, Ch.19.4). */
public final class IntentCall {

    public record AgentCard(String agentId, String description, List<String> capabilities, List<String> taskTypes) {}

    public record Request(String requestText, Map<String, Object> projectContext, List<AgentCard> agents) {}

    /** Token usage of the analyzer's model call, recorded in {@code llm_usage} (Workflow B, Ch.27.2). */
    public record Usage(String provider, String model, int inputTokens, int outputTokens, int latencyMs) {}

    /** {@code intent} keeps the analyzer's camelCase object; the Core re-checks every name against the vocabulary. */
    public record Response(Map<String, Object> intent, Map<String, Integer> relevance, Map<String, String> rationales,
                           Usage usage) {}

    private IntentCall() {}
}
