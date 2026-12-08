package ai.researchworkspace.knowledge.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.knowledge.domain.Evidence;
import ai.researchworkspace.knowledge.domain.Finding;
import ai.researchworkspace.knowledge.domain.KnowledgeErrorCodes;
import ai.researchworkspace.knowledge.repository.FindingRepository;
import ai.researchworkspace.knowledge.repository.FindingRepository.Filter;
import ai.researchworkspace.knowledge.repository.FindingRepository.NewFinding;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.ProjectAccess;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Finding review (blueprint Ch.15.6, Ch.20.11, FR-09). Viewers read; editors approve, reject, edit and bulk-approve.
 *
 * <p>Lifecycle (Fig. 10): PROPOSED -&gt; APPROVED | REJECTED; APPROVED -&gt; REJECTED (withdraw); REJECTED -&gt;
 * APPROVED (reconsider); PROPOSED | APPROVED -&gt; SUPERSEDED when edited. Every change compares the finding's
 * version (409 VERSION_CONFLICT) and is audited. The type never changes on review: approval does not turn a hypothesis
 * into a fact.
 */
@Service
public class FindingService {
    public static final int BULK_MAX = 50;

    public record Detail(Finding finding, List<Evidence> evidence) {}

    public record BulkItem(UUID findingId, Long version) {}

    private final FindingRepository findings;
    private final ProjectAccess access;
    private final AuditService audit;

    public FindingService(FindingRepository findings, ProjectAccess access, AuditService audit) {
        this.findings = findings;
        this.access = access;
        this.audit = audit;
    }

    @Transactional(readOnly = true)
    public Page<Finding> list(UUID userId, UUID projectId, String reviewStatus, String type, Boolean stale,
                              UUID executionId, String cursor, Integer limit) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        if (reviewStatus != null && !Finding.REVIEW_STATUSES.contains(reviewStatus)) {
            throw ApiException.badRequest("reviewStatus must be one of " + Finding.REVIEW_STATUSES);
        }
        if (type != null && !Finding.TYPES.contains(type)) {
            throw ApiException.badRequest("type must be one of " + Finding.TYPES);
        }
        int size = Page.limit(limit);
        List<Finding> rows = findings.list(projectId, new Filter(reviewStatus, type, stale, executionId),
                Cursor.decode(cursor), size);
        if (rows.size() <= size) {
            return new Page<>(rows, null);
        }
        List<Finding> page = rows.subList(0, size);
        return new Page<>(page, new Cursor(page.getLast().createdAt(), page.getLast().id()).encode());
    }

    @Transactional(readOnly = true)
    public Detail get(UUID userId, UUID projectId, UUID findingId) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        Finding f = findings.find(projectId, findingId).orElseThrow(FindingService::notFound);
        return new Detail(f, findings.evidence(projectId, findingId));
    }

    /**
     * Approve for reuse. An UNVERIFIED finding needs {@code acknowledgeUnverified} and a note (422 ACK_REQUIRED); it
     * stays labelled UNVERIFIED. Approving a stale finding counts as re-review and clears the flag.
     */
    @Transactional
    public Finding approve(UUID userId, UUID projectId, UUID findingId, Long version, String note,
                           boolean acknowledgeUnverified) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        Finding f = current(projectId, findingId, version);
        requireStatus(f, Set.of(Finding.PROPOSED, Finding.REJECTED), "approved");
        String cleanNote = note(note);
        Map<String, Object> attributes = new HashMap<>();
        if (Finding.UNVERIFIED.equals(f.findingType())) {
            if (!acknowledgeUnverified || cleanNote == null) {
                throw new ApiException(422, KnowledgeErrorCodes.ACK_REQUIRED,
                        "Approving an UNVERIFIED finding needs acknowledgeUnverified: true and a note");
            }
            attributes.put("unverifiedAcknowledged", true);
        }
        review(f, Finding.APPROVED, userId, cleanNote, attributes);
        return findings.find(projectId, findingId).orElseThrow();
    }

    /** Reject a proposal, or withdraw an approval. Rejected findings are kept for audit but never retrieved. */
    @Transactional
    public Finding reject(UUID userId, UUID projectId, UUID findingId, Long version, String note) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        Finding f = current(projectId, findingId, version);
        requireStatus(f, Set.of(Finding.PROPOSED, Finding.APPROVED), "rejected");
        review(f, Finding.REJECTED, userId, note(note), Map.of());
        return findings.find(projectId, findingId).orElseThrow();
    }

    /**
     * Edit (Ch.15.6 "Editing creates a new finding"): a new finding with the new statement, the same type and
     * evidence, attributed to the user and linked by {@code supersedes_id}; the old one becomes SUPERSEDED. An edit of
     * an APPROVED finding stays approved (the editor reviewed it); an edit of a PROPOSED one stays proposed.
     */
    @Transactional
    public Finding revise(UUID userId, UUID projectId, UUID findingId, Long version, String statement,
                          String category, String note) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        Finding f = current(projectId, findingId, version);
        requireStatus(f, Set.of(Finding.PROPOSED, Finding.APPROVED), "edited");
        String text = statement == null ? "" : statement.strip();
        if (text.length() < 5 || text.length() > Finding.STATEMENT_MAX) {
            throw ApiException.badRequest("statement must be 5-" + Finding.STATEMENT_MAX + " characters");
        }
        String cat = category == null || category.isBlank() ? f.category() : category.strip();
        if (cat.length() > 100) {
            throw ApiException.badRequest("category must be at most 100 characters");
        }
        boolean approved = Finding.APPROVED.equals(f.reviewStatus());
        Map<String, Object> attributes = new LinkedHashMap<>(f.attributes());
        attributes.put("revisedFrom", f.id().toString());
        if (!findings.supersede(projectId, f.id(), f.version())) {
            throw versionConflict();
        }
        UUID id = findings.insert(new NewFinding(projectId, f.executionId(), userId, f.findingType(), cat, text,
                attributes, approved ? Finding.APPROVED : Finding.PROPOSED, approved ? userId : null, note(note),
                f.id()));
        findings.copyEvidence(projectId, f.id(), id);
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), projectId, "finding.edit", "finding",
                f.id().toString(), Outcome.ALLOWED, Map.of("newFindingId", id.toString()), null));
        return findings.find(projectId, id).orElseThrow();
    }

    /**
     * Bulk approval, all or nothing (Ch.15.6 "limited to SUPPORTED with verdict SUPPORTS", risk R2): every finding
     * must be PROPOSED, SUPPORTED, not stale, and have evidence whose verdicts are all SUPPORTS.
     */
    @Transactional
    public List<Finding> bulkApprove(UUID userId, UUID projectId, List<BulkItem> items, String note) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        if (items == null || items.isEmpty() || items.size() > BULK_MAX) {
            throw ApiException.badRequest("items must hold 1-" + BULK_MAX + " findings");
        }
        Set<UUID> ids = new LinkedHashSet<>();
        for (BulkItem i : items) {
            if (i == null || i.findingId() == null || i.version() == null || !ids.add(i.findingId())) {
                throw ApiException.badRequest("each item needs a distinct findingId and its version");
            }
        }
        Map<UUID, Finding> byId = new HashMap<>();
        for (UUID id : ids) {
            byId.put(id, findings.lock(projectId, id).orElseThrow(FindingService::notFound));
        }
        Map<UUID, List<String>> verdicts = findings.verdicts(projectId, ids);
        List<String> refused = new ArrayList<>();
        for (BulkItem i : items) {
            Finding f = byId.get(i.findingId());
            if (f.version() != i.version()) {
                throw versionConflict();
            }
            List<String> v = verdicts.getOrDefault(f.id(), List.of());
            if (!Finding.PROPOSED.equals(f.reviewStatus()) || !Finding.SUPPORTED.equals(f.findingType()) || f.stale()
                    || v.isEmpty() || !v.stream().allMatch(Evidence.SUPPORTS::equals)) {
                refused.add(f.id().toString());
            }
        }
        if (!refused.isEmpty()) {
            throw new ApiException(422, KnowledgeErrorCodes.BULK_NOT_ALLOWED,
                    "Bulk approval takes only proposed, current SUPPORTED findings whose evidence all has verdict "
                            + "SUPPORTS; review the others one by one").with("findingIds", refused);
        }
        String cleanNote = note(note);
        List<Finding> out = new ArrayList<>();
        for (BulkItem i : items) {
            review(byId.get(i.findingId()), Finding.APPROVED, userId, cleanNote, Map.of("bulkApproved", true));
            out.add(findings.find(projectId, i.findingId()).orElseThrow());
        }
        return out;
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private Finding current(UUID projectId, UUID findingId, Long version) {
        if (version == null) {
            throw ApiException.badRequest("version is required");
        }
        Finding f = findings.lock(projectId, findingId).orElseThrow(FindingService::notFound);
        if (f.version() != version) {
            throw versionConflict();
        }
        return f;
    }

    private void review(Finding f, String status, UUID userId, String note, Map<String, Object> attributes) {
        if (!findings.review(f.projectId(), f.id(), f.version(), status, userId, note, attributes)) {
            throw versionConflict();
        }
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("from", f.reviewStatus());
        detail.put("findingType", f.findingType());
        detail.putAll(attributes);
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), f.projectId(),
                "finding." + (Finding.APPROVED.equals(status) ? "approve" : "reject"), "finding", f.id().toString(),
                Outcome.ALLOWED, detail, null));
    }

    private static void requireStatus(Finding f, Set<String> allowed, String action) {
        if (!allowed.contains(f.reviewStatus())) {
            throw ApiException.conflict(KnowledgeErrorCodes.NOT_REVIEWABLE,
                    "A " + f.reviewStatus() + " finding cannot be " + action);
        }
    }

    private static String note(String note) {
        if (note == null || note.isBlank()) {
            return null;
        }
        if (note.length() > Finding.NOTE_MAX) {
            throw ApiException.badRequest("note must be at most " + Finding.NOTE_MAX + " characters");
        }
        return note.strip();
    }

    private static ApiException versionConflict() {
        return ApiException.conflict(KnowledgeErrorCodes.VERSION_CONFLICT,
                "The finding was changed by someone else; reload it and try again");
    }

    private static ApiException notFound() {
        return ApiException.notFound("Finding not found");
    }
}
