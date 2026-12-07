package ai.researchworkspace.knowledge.service;

import ai.researchworkspace.knowledge.domain.TitleFingerprint;
import ai.researchworkspace.knowledge.repository.KnowledgeRepository;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the document module needs from the Knowledge Hub, which owns sources, findings and evidence (Ch.7.1). Callers
 * have already checked project access; every method joins the caller's transaction.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class DocumentKnowledge {
    private final KnowledgeRepository knowledge;

    public DocumentKnowledge(KnowledgeRepository knowledge) {
        this.knowledge = knowledge;
    }

    /** The PAPER source an uploaded file is linked to; titled after the file until extraction finds the real one. */
    public UUID createUploadedPaper(UUID projectId, String title) {
        return knowledge.insertUploadedPaper(projectId, title, TitleFingerprint.of(title));
    }

    /** Findings that cite the document's passages (the {@code affectedFindings} of DELETE, Ch.20.10). */
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    public int findingsCiting(UUID projectId, UUID documentId) {
        return knowledge.countFindingsCitingDocument(projectId, documentId);
    }

    /**
     * Before a document's chunks are deleted (Ch.17.8): first the citing findings become stale, then their evidence
     * keeps its quote but points at {@code sourceId} instead of a chunk. Returns the findings marked stale.
     */
    public int releaseDocument(UUID projectId, UUID documentId, UUID sourceId) {
        int stale = knowledge.markFindingsCitingDocumentStale(projectId, documentId);
        knowledge.detachEvidenceFromDocument(projectId, documentId, sourceId);
        return stale;
    }
}
