package ai.researchworkspace.document.service;

import ai.researchworkspace.document.repository.DocumentRepository;
import java.util.Collection;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Document facts other modules may ask for. Callers have already checked project access. */
@Service
public class DocumentQueries {
    /** Statuses whose text is usable by agents (Ch.22: PARTIAL means some pages failed but the rest are indexed). */
    public static final Set<String> USABLE = Set.of("READY", "PARTIAL");

    private final DocumentRepository documents;

    public DocumentQueries(DocumentRepository documents) {
        this.documents = documents;
    }

    /** Documents of the project in READY or PARTIAL (prerequisite READY_DOCUMENTS). */
    public long usableCount(UUID projectId) {
        return documents.countUsable(projectId);
    }

    /** Status per document id, only for documents of this project that are not deleted. */
    public Map<UUID, String> statuses(UUID projectId, Collection<UUID> ids) {
        return documents.statuses(projectId, ids);
    }
}
