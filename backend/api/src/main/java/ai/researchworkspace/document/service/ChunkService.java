package ai.researchworkspace.document.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.document.domain.ChunkView;
import ai.researchworkspace.document.repository.ChunkRepository;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.ProjectAccess;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Reads one cited passage for the evidence drawer (Ch.24.6). */
@Service
public class ChunkService {
    private final ProjectAccess access;
    private final ChunkRepository chunks;

    public ChunkService(ProjectAccess access, ChunkRepository chunks) {
        this.access = access;
        this.chunks = chunks;
    }

    @Transactional(readOnly = true)
    public ChunkView get(UUID userId, UUID projectId, UUID chunkId) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        return chunks.find(projectId, chunkId).orElseThrow(() -> ApiException.notFound("Passage not found"));
    }
}
