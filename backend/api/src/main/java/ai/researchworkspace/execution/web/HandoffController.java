package ai.researchworkspace.execution.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.execution.domain.Handoff;
import ai.researchworkspace.execution.service.ExecutionService.Accepted;
import ai.researchworkspace.execution.service.HandoffService;
import ai.researchworkspace.execution.service.HandoffService.AcceptCommand;
import ai.researchworkspace.execution.web.ExecutionDtos.ExecutionAccepted;
import ai.researchworkspace.execution.web.ExecutionDtos.PageResponse;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.Map;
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

/** Handoffs API (blueprint Ch.20.8). The reason is agent-generated text and is labelled so in the client. */
@RestController
class HandoffController {
    private final HandoffService handoffs;

    HandoffController(HandoffService handoffs) {
        this.handoffs = handoffs;
    }

    record HandoffView(UUID handoffId, UUID sourceExecutionId, String sourceAgentId, String neededCapability,
                       String suggestedAgentId, String reason, boolean reasonIsAgentGenerated,
                       Map<String, Object> proposedInput, String status, UUID targetExecutionId, Instant decidedAt,
                       Instant createdAt, Instant expiresAt) {
        static HandoffView of(Handoff h) {
            return new HandoffView(h.id(), h.sourceExecutionId(), h.sourceAgentId(), h.neededCapability(),
                    h.suggestedAgentId(), h.reason(), true, h.proposedInput(), h.status(), h.targetExecutionId(),
                    h.decidedAt(), h.createdAt(), h.createdAt().plus(Handoff.TTL));
        }
    }

    /** {@code input} replaces the proposed input when given (it is editable before approval, Ch.14.3). */
    record AcceptRequest(@NotNull UUID conversationId, @Size(max = 100) String agentId, Map<String, Object> input) {}

    @GetMapping("/api/v1/projects/{projectId}/handoffs")
    PageResponse<HandoffView> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                   @RequestParam(required = false) String status,
                                   @RequestParam(required = false) UUID sourceExecutionId,
                                   @RequestParam(required = false) String cursor,
                                   @RequestParam(required = false) Integer limit) {
        Page<Handoff> page = handoffs.list(user.id(), projectId, status, sourceExecutionId, cursor, limit);
        return new PageResponse<>(page.items().stream().map(HandoffView::of).toList(), page.nextCursor());
    }

    @PostMapping("/api/v1/projects/{projectId}/handoffs/{handoffId}/accept")
    ResponseEntity<ExecutionAccepted> accept(@AuthenticationPrincipal AuthenticatedUser user,
                                             @PathVariable UUID projectId, @PathVariable UUID handoffId,
                                             @RequestHeader(name = "Idempotency-Key", required = false) String key,
                                             @Valid @RequestBody AcceptRequest body) {
        Accepted a = handoffs.accept(user.id(), projectId, handoffId, key,
                new AcceptCommand(body.conversationId(), body.agentId(), body.input()));
        return ResponseEntity.accepted().location(URI.create("/api/v1/executions/" + a.executionId()))
                .body(ExecutionAccepted.of(a));
    }

    @PostMapping("/api/v1/projects/{projectId}/handoffs/{handoffId}/decline")
    ResponseEntity<Void> decline(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                 @PathVariable UUID handoffId) {
        handoffs.decline(user.id(), projectId, handoffId);
        return ResponseEntity.noContent().build();
    }
}
