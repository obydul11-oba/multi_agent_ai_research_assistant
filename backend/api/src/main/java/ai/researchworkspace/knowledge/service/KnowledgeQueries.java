package ai.researchworkspace.knowledge.service;

import ai.researchworkspace.knowledge.repository.KnowledgeRepository;
import java.util.Collection;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Knowledge facts other modules may ask for. Callers have already checked project access. */
@Service
public class KnowledgeQueries {
    private final KnowledgeRepository knowledge;

    public KnowledgeQueries(KnowledgeRepository knowledge) {
        this.knowledge = knowledge;
    }

    /** Findings with review status APPROVED (prerequisite APPROVED_FINDINGS). */
    public long approvedFindings(UUID projectId) {
        return knowledge.approvedFindings(projectId);
    }

    /** Chunk ids from {@code chunkIds} that belong to the project (Ch.11.11 result validation). */
    public Set<UUID> chunksInProject(UUID projectId, Collection<UUID> chunkIds) {
        return knowledge.chunksInProject(projectId, chunkIds);
    }
}
