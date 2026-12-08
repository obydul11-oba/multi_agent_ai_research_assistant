package ai.researchworkspace.knowledge.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.knowledge.service.SourceService;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.MergeDecision;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.PageResponse;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.SourcePatch;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.SourceView;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PatchMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Research sources (blueprint Ch.20.11 {@code GET /sources}, {@code PATCH /sources/{sourceId}}). */
@RestController
@RequestMapping("/api/v1/projects/{projectId}/sources")
class SourceController {
    private final SourceService sources;

    SourceController(SourceService sources) {
        this.sources = sources;
    }

    @GetMapping
    PageResponse<SourceView> list(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                                  @RequestParam(required = false) String inclusion,
                                  @RequestParam(required = false) String verificationStatus,
                                  @RequestParam(required = false) String cursor,
                                  @RequestParam(required = false) Integer limit) {
        var page = sources.list(user.id(), projectId, FindingController.blankToNull(inclusion),
                FindingController.blankToNull(verificationStatus), cursor, limit);
        return new PageResponse<>(page.items().stream().map(SourceView::of).toList(), page.nextCursor());
    }

    @GetMapping("/{sourceId}")
    SourceView get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                   @PathVariable UUID sourceId) {
        return SourceView.of(sources.get(user.id(), projectId, sourceId));
    }

    /** Confirm or dismiss a merge proposal (Ch.24.5; route added by deviation D80). */
    @PostMapping("/{sourceId}/merge")
    SourceView merge(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                     @PathVariable UUID sourceId, @Valid @RequestBody MergeDecision body) {
        return SourceView.of(sources.decideMerge(user.id(), projectId, sourceId, body.decision()));
    }

    @PatchMapping("/{sourceId}")
    SourceView patch(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                     @PathVariable UUID sourceId, @Valid @RequestBody SourcePatch body) {
        return SourceView.of(sources.setInclusion(user.id(), projectId, sourceId, body.inclusion()));
    }
}
