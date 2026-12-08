package ai.researchworkspace.knowledge.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.knowledge.service.FindingService;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.ApproveRequest;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.BulkApproveRequest;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.BulkApproveResponse;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.FindingDetailView;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.FindingView;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.PageResponse;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.RejectRequest;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.ReviewResponse;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.ReviseRequest;
import jakarta.validation.Valid;
import java.net.URI;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Findings and their review (blueprint Ch.20.11, Ch.15.6, FR-09). */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/findings")
class FindingController {
    private final FindingService findings;

    FindingController(FindingService findings) {
        this.findings = findings;
    }

    @GetMapping
    PageResponse<FindingView> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                   @RequestParam(required = false) String reviewStatus,
                                   @RequestParam(required = false) String type,
                                   @RequestParam(required = false) Boolean stale,
                                   @RequestParam(required = false) UUID executionId,
                                   @RequestParam(required = false) String cursor,
                                   @RequestParam(required = false) Integer limit) {
        var page = findings.list(user.id(), projectId, blankToNull(reviewStatus), blankToNull(type), stale,
                executionId, cursor, limit);
        return new PageResponse<>(page.items().stream().map(FindingView::of).toList(), page.nextCursor());
    }

    @GetMapping("/{findingId}")
    FindingDetailView get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                          @PathVariable UUID findingId) {
        return FindingDetailView.of(findings.get(user.id(), projectId, findingId));
    }

    @PostMapping("/{findingId}/approve")
    ReviewResponse approve(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                           @PathVariable UUID findingId, @Valid @RequestBody ApproveRequest body) {
        return ReviewResponse.of(findings.approve(user.id(), projectId, findingId, body.version(), body.note(),
                Boolean.TRUE.equals(body.acknowledgeUnverified())));
    }

    @PostMapping("/{findingId}/reject")
    ReviewResponse reject(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                          @PathVariable UUID findingId, @Valid @RequestBody RejectRequest body) {
        return ReviewResponse.of(findings.reject(user.id(), projectId, findingId, body.version(), body.note()));
    }

    /** Edit: creates a new finding that supersedes this one (Ch.15.6). */
    @PostMapping("/{findingId}/revise")
    ResponseEntity<FindingView> revise(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                       @PathVariable UUID findingId, @Valid @RequestBody ReviseRequest body) {
        var f = findings.revise(user.id(), projectId, findingId, body.version(), body.statement(), body.category(),
                body.note());
        return ResponseEntity.created(URI.create("/api/v1/projects/" + projectId + "/findings/" + f.id()))
                .body(FindingView.of(f));
    }

    @PostMapping("/bulk-approve")
    BulkApproveResponse bulkApprove(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                    @Valid @RequestBody BulkApproveRequest body) {
        return new BulkApproveResponse(findings.bulkApprove(user.id(), projectId, body.items(), body.note()).stream()
                .map(ReviewResponse::of).toList());
    }

    static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }
}
