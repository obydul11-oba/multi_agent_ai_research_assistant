package ai.researchworkspace.document.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.document.domain.ChunkView;
import ai.researchworkspace.document.service.ChunkService;
import java.util.UUID;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RestController;

/**
 * One passage of a project document, for the evidence drawer: the cited quote is shown in its passage with page and
 * section (Ch.24.6; route added by deviation D81).
 */
@RestController
class ChunkController {
    record PassageView(UUID chunkId, UUID documentId, String filename, int versionNo, String chunkType,
                       String section, int pageStart, int pageEnd, String text, boolean current) {
        static PassageView of(ChunkView c) {
            return new PassageView(c.chunkId(), c.documentId(), c.filename(), c.versionNo(), c.chunkType(),
                    c.section(), c.pageStart(), c.pageEnd(), c.content(), c.active());
        }
    }

    private final ChunkService chunks;

    ChunkController(ChunkService chunks) {
        this.chunks = chunks;
    }

    @GetMapping("/api/v1/projects/{projectId}/chunks/{chunkId}")
    PassageView get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID projectId,
                    @PathVariable UUID chunkId) {
        return PassageView.of(chunks.get(user.id(), projectId, chunkId));
    }
}
