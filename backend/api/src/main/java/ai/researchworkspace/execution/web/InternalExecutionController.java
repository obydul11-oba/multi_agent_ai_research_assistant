package ai.researchworkspace.execution.web;

import ai.researchworkspace.execution.domain.ExecutionStatus;
import ai.researchworkspace.execution.domain.WorkerReports.ToolLog;
import ai.researchworkspace.execution.domain.WorkerReports.Usage;
import ai.researchworkspace.execution.service.WorkerService;
import ai.researchworkspace.knowledge.domain.Passage;
import ai.researchworkspace.execution.service.WorkerService.Claim;
import ai.researchworkspace.execution.service.WorkerService.Heartbeat;
import ai.researchworkspace.execution.service.WorkerService.Result;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Worker callbacks (blueprint Ch.19.4), Python → Java. The service token (issuer {@code agent-runtime}) is checked by
 * {@code InternalSecurityConfig}; every attempt-scoped call also needs the grant from the claim in
 * {@value #GRANT_HEADER}.
 */
@RestController
@RequestMapping("/internal/v1/executions/{executionId}")
class InternalExecutionController {
    static final String GRANT_HEADER = "X-Execution-Grant";

    record ClaimRequest(@NotBlank @Size(max = 100) String workerId) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record ClaimResponse(String userAnswer, String grantToken, Map<String, Object> spec, UUID resumeCheckpointOf) {
        static ClaimResponse of(Claim c) {
            return new ClaimResponse(c.userAnswer(), c.grantToken(), c.spec(), c.resumeCheckpointOf());
        }
    }

    record HeartbeatResponse(boolean cancelRequested, Instant leaseExpiresAt) {
        static HeartbeatResponse of(Heartbeat h) {
            return new HeartbeatResponse(h.cancelRequested(), h.leaseExpiresAt());
        }
    }

    record EventRequest(@NotBlank String type, Map<String, Object> data) {}

    record EventResponse(int seq) {}

    record ToolLogItem(@NotBlank @Size(max = 200) String callId, @NotBlank String toolId,
                       @NotBlank @Pattern(regexp = "OK|DENIED|INVALID_INPUT|INVALID_OUTPUT|TIMEOUT|RATE_LIMITED|ERROR")
                       String outcome,
                       Map<String, Object> argsRedacted,
                       @Pattern(regexp = "[0-9a-f]{64}") String resultDigest,
                       Map<String, Object> resultSummary,
                       @NotNull @Min(0) Integer latencyMs,
                       @Min(0) Long costMicroUsd) {}

    record ToolLogBatch(@NotEmpty List<@Valid ToolLogItem> items) {}

    record UsageItem(@NotBlank @Size(max = 50) String purpose, @NotBlank @Size(max = 50) String provider,
                     @NotBlank @Size(max = 100) String model, @NotNull @Min(0) Integer inputTokens,
                     @Min(0) Integer cachedTokens, @NotNull @Min(0) Integer outputTokens,
                     @Min(0) Long costMicroUsd, @Min(0) Integer latencyMs) {}

    record UsageBatch(@NotEmpty List<@Valid UsageItem> items) {}

    record ResultRequest(@NotBlank String status, Map<String, Object> output, Map<String, Object> question,
                         List<String> validationNotes, Long tokens, Map<String, Object> contextManifest,
                         String errorClass, String errorCode, String errorMessage, Boolean retryable,
                         @Min(0) Integer retryAfterSeconds) {}

    record ResultResponse(String status) {}

    record SearchRequest(@NotEmpty List<String> queries, Integer limit, List<List<Double>> embeddings,
                         String embeddingModel) {}

    /** Field names match the runtime's {@code Passage} model (snake_case, Ch.20.1). */
    record PassageView(String chunk_id, String document_id, String title, int page_start, String section, String text) {
        static PassageView of(Passage p) {
            return new PassageView(p.chunkId().toString(), p.documentId().toString(), p.title(), p.pageStart(),
                    p.section(), p.text());
        }
    }

    record SearchResponse(List<PassageView> passages) {}

    private final WorkerService worker;

    InternalExecutionController(WorkerService worker) {
        this.worker = worker;
    }

    @PostMapping("/attempts")
    ResponseEntity<ClaimResponse> claim(@PathVariable UUID executionId, @Valid @RequestBody ClaimRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ClaimResponse.of(worker.claim(executionId, body.workerId())));
    }

    @PostMapping("/knowledge/search")
    SearchResponse search(@PathVariable UUID executionId,
                          @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                          @Valid @RequestBody SearchRequest body) {
        return new SearchResponse(worker.searchKnowledge(grant, executionId, body.queries(), body.limit(),
                body.embeddings(), body.embeddingModel()).stream().map(PassageView::of).toList());
    }

    @PostMapping("/attempts/{attemptNo}/heartbeat")
    HeartbeatResponse heartbeat(@PathVariable UUID executionId, @PathVariable int attemptNo,
                                @RequestHeader(name = GRANT_HEADER, required = false) String grant) {
        return HeartbeatResponse.of(worker.heartbeat(grant, executionId, attemptNo));
    }

    @PostMapping("/attempts/{attemptNo}/events")
    ResponseEntity<EventResponse> event(@PathVariable UUID executionId, @PathVariable int attemptNo,
                                        @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                                        @Valid @RequestBody EventRequest body) {
        int seq = worker.event(grant, executionId, attemptNo, body.type(), body.data());
        return ResponseEntity.status(HttpStatus.CREATED).body(new EventResponse(seq));
    }

    @PostMapping("/attempts/{attemptNo}/tool-logs")
    ResponseEntity<Void> toolLogs(@PathVariable UUID executionId, @PathVariable int attemptNo,
                                  @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                                  @Valid @RequestBody ToolLogBatch body) {
        worker.toolLogs(grant, executionId, attemptNo, body.items().stream()
                .map(i -> new ToolLog(i.callId(), i.toolId(), i.outcome(), i.argsRedacted(), i.resultDigest(),
                        i.resultSummary(), i.latencyMs(), i.costMicroUsd() == null ? 0 : i.costMicroUsd()))
                .toList());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/attempts/{attemptNo}/usage")
    ResponseEntity<Void> usage(@PathVariable UUID executionId, @PathVariable int attemptNo,
                               @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                               @Valid @RequestBody UsageBatch body) {
        worker.usage(grant, executionId, attemptNo, body.items().stream()
                .map(i -> new Usage(i.purpose(), i.provider(), i.model(), i.inputTokens(),
                        i.cachedTokens() == null ? 0 : i.cachedTokens(), i.outputTokens(),
                        i.costMicroUsd() == null ? 0 : i.costMicroUsd(), i.latencyMs() == null ? 0 : i.latencyMs()))
                .toList());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/attempts/{attemptNo}/result")
    ResultResponse result(@PathVariable UUID executionId, @PathVariable int attemptNo,
                          @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                          @Valid @RequestBody ResultRequest body) {
        ExecutionStatus s = worker.result(grant, executionId, attemptNo, new Result(body.status(), body.output(),
                body.question(), body.validationNotes(), body.contextManifest(), body.errorClass(), body.errorCode(),
                body.errorMessage(), body.retryAfterSeconds()));
        return new ResultResponse(s.name());
    }
}
