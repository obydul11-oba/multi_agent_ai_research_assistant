package ai.researchworkspace.knowledge.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.knowledge.domain.KnowledgeErrorCodes;
import ai.researchworkspace.knowledge.domain.Source;
import ai.researchworkspace.knowledge.repository.SourceRepository;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.ProjectAccess;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Research sources with their verification status (blueprint Ch.20.11 sources, Ch.24.4). */
@Service
public class SourceService {
    private final SourceRepository sources;
    private final ProjectAccess access;
    private final AuditService audit;

    public SourceService(SourceRepository sources, ProjectAccess access, AuditService audit) {
        this.sources = sources;
        this.access = access;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public Page<Source> list(UUID userId, UUID projectId, String inclusion, String verificationStatus, String cursor,
                             Integer limit) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        if (inclusion != null && !Source.INCLUSIONS.contains(inclusion)) {
            throw ApiException.badRequest("inclusion must be one of " + Source.INCLUSIONS);
        }
        if (verificationStatus != null && !Source.VERIFICATION_STATUSES.contains(verificationStatus)) {
            throw ApiException.badRequest("verificationStatus must be one of " + Source.VERIFICATION_STATUSES);
        }
        int size = Page.limit(limit);
        List<Source> rows = sources.list(projectId, inclusion, verificationStatus, Cursor.decode(cursor), size);
        if (rows.size() <= size) {
            return new Page<>(rows, null);
        }
        List<Source> page = rows.subList(0, size);
        return new Page<>(page, new Cursor(page.getLast().createdAt(), page.getLast().id()).encode());
    }

    @Transactional(readOnly = true)
    public Source get(UUID userId, UUID projectId, UUID sourceId) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        return sources.find(projectId, sourceId).orElseThrow(SourceService::notFound);
    }

    /** Include or exclude a source (Ch.20.11 PATCH). EXCLUDED sources are not readable by agents (Ch.15.2). */
    @Transactional
    public Source setInclusion(UUID userId, UUID projectId, UUID sourceId, String inclusion) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        if (inclusion == null || !Source.INCLUSIONS.contains(inclusion)) {
            throw ApiException.badRequest("inclusion must be one of " + Source.INCLUSIONS);
        }
        Source before = sources.find(projectId, sourceId).orElseThrow(SourceService::notFound);
        if (!before.inclusion().equals(inclusion)) {
            sources.setInclusion(projectId, sourceId, inclusion);
            audit.record(new AuditEvent(ActorType.USER, userId.toString(), projectId, "source.inclusion", "source",
                    sourceId.toString(), Outcome.ALLOWED, Map.of("from", before.inclusion(), "to", inclusion),
                    null));
        }
        return sources.find(projectId, sourceId).orElseThrow(SourceService::notFound);
    }

    /**
     * The user's decision on a merge proposal (Ch.24.5 "user confirms"): CONFIRM keeps the link and excludes the
     * duplicate; DISMISS removes the link. Only an open proposal can be decided.
     */
    @Transactional
    public Source decideMerge(UUID userId, UUID projectId, UUID sourceId, String decision) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        if (!"CONFIRM".equals(decision) && !"DISMISS".equals(decision)) {
            throw ApiException.badRequest("decision must be CONFIRM or DISMISS");
        }
        Source before = sources.find(projectId, sourceId).orElseThrow(SourceService::notFound);
        if (!"PROPOSED".equals(before.mergeStatus())) {
            throw ApiException.conflict(KnowledgeErrorCodes.NOT_A_MERGE_PROPOSAL,
                    "This source is not an open merge proposal");
        }
        try {
            boolean done = "CONFIRM".equals(decision)
                    ? sources.confirmMerge(projectId, sourceId) : sources.dismissMerge(projectId, sourceId);
            if (!done) {
                throw ApiException.conflict(KnowledgeErrorCodes.NOT_A_MERGE_PROPOSAL,
                        "This source is not an open merge proposal");
            }
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict(KnowledgeErrorCodes.DUPLICATE_DOI,
                    "Another source in the project has the same DOI; confirm the merge instead");
        }
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), projectId, "source.merge." + decision
                .toLowerCase(), "source", sourceId.toString(), Outcome.ALLOWED,
                Map.of("duplicateOf", before.duplicateOfId().toString()), null));
        return sources.find(projectId, sourceId).orElseThrow(SourceService::notFound);
    }

    private static ApiException notFound() {
        return ApiException.notFound("Source not found");
    }
}
