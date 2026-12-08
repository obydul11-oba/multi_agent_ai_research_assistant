package ai.researchworkspace.knowledge.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.knowledge.service.KnowledgeSearchService;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.SearchItem;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.SearchRequest;
import ai.researchworkspace.knowledge.web.KnowledgeDtos.SearchResponse;
import jakarta.validation.Valid;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/** {@code POST /api/v1/projects/{projectId}/knowledge/search} (blueprint Ch.20.11, FR-10). */
@RestController
class KnowledgeSearchController {
    private final KnowledgeSearchService search;

    KnowledgeSearchController(KnowledgeSearchService search) {
        this.search = search;
    }

    @PostMapping("/api/v1/projects/{projectId}/knowledge/search")
    SearchResponse search(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                          @Valid @RequestBody SearchRequest body) {
        var r = search.search(user.id(), projectId, body.query(), body.types(), body.limit());
        return new SearchResponse(r.items().stream().map(SearchItem::of).toList(), r.degraded(), r.embeddingModel());
    }
}
