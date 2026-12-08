package ai.researchworkspace.execution.web;

import ai.researchworkspace.execution.service.ExecutionTimelineService;
import ai.researchworkspace.execution.web.ExecutionDtos.TimelineResponse;
import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.execution.domain.Execution;
import ai.researchworkspace.execution.service.ExecutionService;
import ai.researchworkspace.execution.service.ExecutionService.Accepted;
import ai.researchworkspace.execution.service.ExecutionService.StartCommand;
import ai.researchworkspace.execution.web.ExecutionDtos.AnswerRequest;
import ai.researchworkspace.execution.web.ExecutionDtos.CancelResponse;
import ai.researchworkspace.execution.web.ExecutionDtos.ExecutionAccepted;
import ai.researchworkspace.execution.web.ExecutionDtos.ExecutionSummary;
import ai.researchworkspace.execution.web.ExecutionDtos.ExecutionView;
import ai.researchworkspace.execution.web.ExecutionDtos.PageResponse;
import ai.researchworkspace.execution.web.ExecutionDtos.ReuseRequest;
import ai.researchworkspace.execution.web.ExecutionDtos.ReuseResponse;
import ai.researchworkspace.execution.web.ExecutionDtos.StartExecutionRequest;
import ai.researchworkspace.execution.web.ExecutionDtos.AnswerAccepted;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Executions API (blueprint Ch.11.12, Ch.20.7). The SSE stream is {@link ExecutionEventsController}. */
@RestController
class ExecutionController {
    private final ExecutionService executions;
    private final ExecutionTimelineService timelines;

    ExecutionController(ExecutionService executions, ExecutionTimelineService timelines) {
        this.executions = executions;
        this.timelines = timelines;
    }

    /** Stored events and spend of a run, for the execution monitor (Ch.21.2 #10). */
    @GetMapping("/api/v1/executions/{executionId}/timeline")
    TimelineResponse timeline(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID executionId) {
        return TimelineResponse.of(timelines.timeline(user.id(), executionId));
    }

    @PostMapping("/api/v1/projects/{projectId}/executions")
    ResponseEntity<ExecutionAccepted> start(@AuthenticationPrincipal AuthenticatedUser user,
                                            @PathVariable UUID projectId,
                                            @RequestHeader(name = "Idempotency-Key", required = false) String key,
                                            @Valid @RequestBody StartExecutionRequest body) {
        Accepted a = executions.start(user.id(), projectId, key, new StartCommand(body.agentId(),
                body.conversationId(), body.recommendationId(), body.input()));
        return ResponseEntity.accepted().location(URI.create("/api/v1/executions/" + a.executionId()))
                .body(ExecutionAccepted.of(a));
    }

    @GetMapping("/api/v1/projects/{projectId}/executions")
    PageResponse<ExecutionSummary> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                        @RequestParam(required = false) String agentId,
                                        @RequestParam(required = false) String status,
                                        @RequestParam(required = false) UUID conversationId,
                                        @RequestParam(required = false) String cursor,
                                        @RequestParam(required = false) Integer limit) {
        Page<Execution> page = executions.list(user.id(), projectId, agentId, status, conversationId, cursor, limit);
        return new PageResponse<>(page.items().stream().map(ExecutionSummary::of).toList(), page.nextCursor());
    }

    @GetMapping("/api/v1/executions/{executionId}")
    ExecutionView get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID executionId) {
        var d = executions.get(user.id(), executionId);
        return ExecutionView.of(d.execution(), d.output().orElse(null));
    }

    @PostMapping("/api/v1/executions/{executionId}/cancel")
    ResponseEntity<CancelResponse> cancel(@AuthenticationPrincipal AuthenticatedUser user,
                                          @PathVariable UUID executionId) {
        Execution e = executions.cancel(user.id(), executionId);
        return ResponseEntity.accepted().body(new CancelResponse(e.id(), e.status().name(), e.cancelRequested()));
    }

    @PostMapping("/api/v1/executions/{executionId}/answer")
    ResponseEntity<AnswerAccepted> answer(@AuthenticationPrincipal AuthenticatedUser user,
                                          @PathVariable UUID executionId, @Valid @RequestBody AnswerRequest body) {
        Execution e = executions.answer(user.id(), executionId, body.answer());
        return ResponseEntity.accepted().body(new AnswerAccepted(e.status().name()));
    }

    @PostMapping("/api/v1/executions/{executionId}/resume")
    ResponseEntity<ExecutionAccepted> resume(@AuthenticationPrincipal AuthenticatedUser user,
                                             @PathVariable UUID executionId,
                                             @RequestHeader(name = "Idempotency-Key", required = false) String key) {
        Accepted a = executions.resume(user.id(), executionId, key);
        return ResponseEntity.accepted().location(URI.create("/api/v1/executions/" + a.executionId()))
                .body(ExecutionAccepted.of(a));
    }

    @PostMapping("/api/v1/executions/{executionId}/output/reuse")
    ReuseResponse reuse(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID executionId,
                        @Valid @RequestBody ReuseRequest body) {
        return new ReuseResponse(executions.decideReuse(user.id(), executionId, body.decision()));
    }
}
