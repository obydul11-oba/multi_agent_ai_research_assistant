package ai.researchworkspace.execution.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.execution.service.ExecutionService;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.servlet.mvc.method.annotation.SseEmitter;

/** {@code GET /api/v1/executions/{id}/events}: live progress as Server-Sent Events (Ch.20.7, Ch.20.12). */
@RestController
class ExecutionEventsController {
    private final ExecutionService executions;
    private final ExecutionStreams streams;

    ExecutionEventsController(ExecutionService executions, ExecutionStreams streams) {
        this.executions = executions;
        this.streams = streams;
    }

    @GetMapping(path = "/api/v1/executions/{executionId}/events", produces = MediaType.TEXT_EVENT_STREAM_VALUE)
    ResponseEntity<SseEmitter> events(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID executionId,
                                      @RequestHeader(name = "Last-Event-ID", required = false) String lastEventId) {
        executions.requireVisible(user.id(), executionId);   // 404 for outsiders
        SseEmitter emitter = streams.open(user.id(), executionId, parse(lastEventId));
        return ResponseEntity.ok()
                .header("Cache-Control", "no-cache")
                .header("X-Accel-Buffering", "no")   // disable proxy buffering (Ch.20.12)
                .contentType(MediaType.TEXT_EVENT_STREAM)
                .body(emitter);
    }

    private static int parse(String lastEventId) {
        if (lastEventId == null || lastEventId.isBlank()) {
            return 0;
        }
        try {
            return Math.max(0, Integer.parseInt(lastEventId.strip()));
        } catch (NumberFormatException e) {
            return 0;
        }
    }
}
