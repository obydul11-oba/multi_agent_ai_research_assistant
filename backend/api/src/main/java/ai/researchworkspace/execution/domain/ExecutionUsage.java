package ai.researchworkspace.execution.domain;

/** What one execution spent, summed over its attempts: model calls from {@code llm_usage}, tool calls from the log. */
public record ExecutionUsage(int llmCalls, long inputTokens, long outputTokens, int toolCalls, long costMicroUsd) {}
