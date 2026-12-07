package ai.researchworkspace.execution.domain;

import java.util.Map;

/** Batched reports a worker sends for an attempt (Ch.19.4 tool-logs and usage). */
public final class WorkerReports {
    /** One tool call (Ch.16.5): arguments are redacted by the runtime; results are summarised, not stored. */
    public record ToolLog(String callId, String toolId, String outcome, Map<String, Object> argsRedacted,
                          String resultDigest, Map<String, Object> resultSummary, int latencyMs, long costMicroUsd) {}

    /** One LLM call's token use and cost. */
    public record Usage(String purpose, String provider, String model, int inputTokens, int cachedTokens,
                        int outputTokens, long costMicroUsd, int latencyMs) {}

    private WorkerReports() {}
}
