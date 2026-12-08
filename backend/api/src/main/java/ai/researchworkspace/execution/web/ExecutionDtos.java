package ai.researchworkspace.execution.web;

import ai.researchworkspace.execution.service.ExecutionTimelineService;
import ai.researchworkspace.execution.domain.Execution;
import ai.researchworkspace.execution.domain.ExecutionOutput;
import ai.researchworkspace.execution.service.ExecutionService;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** Request and response bodies of the executions API (blueprint Ch.20.7, Appendix D ExecutionDtos). */
final class ExecutionDtos {

    record StartExecutionRequest(
            @NotBlank String agentId,
            @NotNull UUID conversationId,
            UUID recommendationId,
            @NotNull Map<String, Object> input) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ExecutionAccepted(UUID executionId, String status, String eventsUrl, UUID resumedFromId) {
        static ExecutionAccepted of(ExecutionService.Accepted a) {
            return new ExecutionAccepted(a.executionId(), a.status().name(), a.eventsUrl(), a.resumedFromId());
        }
    }

    record OutputView(UUID outputId, String schemaId, Map<String, Object> payload, String renderedMarkdown,
                      Map<String, Object> validationReport, String reuseStatus, Instant createdAt) {
        static OutputView of(ExecutionOutput o) {
            return new OutputView(o.id(), o.schemaId(), o.payload(), o.renderedMarkdown(), o.validationReport(),
                    o.reuseStatus(), o.createdAt());
        }
    }

    record ErrorView(String code, String message) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record ExecutionView(UUID executionId, UUID projectId, UUID conversationId, String agentId, String status,
                         int attemptCount, boolean cancelRequested, Map<String, Object> pendingQuestion,
                         UUID resumedFromId, Instant createdAt, Instant startedAt, Instant finishedAt,
                         OutputView output, ErrorView error) {
        static ExecutionView of(Execution e, ExecutionOutput output) {
            return new ExecutionView(e.id(), e.projectId(), e.conversationId(), e.agentId(), e.status().name(),
                    e.attemptCount(), e.cancelRequested(), e.pendingQuestion(), e.resumedFromId(), e.createdAt(),
                    e.startedAt(), e.finishedAt(), output == null ? null : OutputView.of(output),
                    e.errorCode() == null ? null : new ErrorView(e.errorCode(), e.errorMessage()));
        }
    }

    record ExecutionSummary(UUID executionId, String agentId, String status, UUID conversationId, Instant createdAt,
                            Instant finishedAt) {
        static ExecutionSummary of(Execution e) {
            return new ExecutionSummary(e.id(), e.agentId(), e.status().name(), e.conversationId(), e.createdAt(),
                    e.finishedAt());
        }
    }

    record CancelResponse(UUID executionId, String status, boolean cancelRequested) {}

    record AnswerRequest(@NotBlank @Size(max = ExecutionService.ANSWER_MAX) String answer) {}

    record AnswerAccepted(String status) {}

    record ReuseRequest(@NotBlank String decision) {}

    record ReuseResponse(String reuseStatus) {}

    record TimelineEvent(int seq, String type, Map<String, Object> payload, Instant createdAt) {}

    record UsageView(int llmCalls, long inputTokens, long outputTokens, int toolCalls, long costMicroUsd) {}

    record TimelineResponse(List<TimelineEvent> events, boolean truncated, UsageView usage) {
        static TimelineResponse of(ExecutionTimelineService.Timeline t) {
            var u = t.usage();
            return new TimelineResponse(t.events().stream()
                    .map(e -> new TimelineEvent(e.seq(), e.type(), e.payload(), e.createdAt())).toList(),
                    t.truncated(), new UsageView(u.llmCalls(), u.inputTokens(), u.outputTokens(), u.toolCalls(),
                            u.costMicroUsd()));
        }
    }

    record PageResponse<T>(List<T> items, String nextCursor) {}

    private ExecutionDtos() {}
}
