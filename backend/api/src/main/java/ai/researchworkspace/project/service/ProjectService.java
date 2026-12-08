package ai.researchworkspace.project.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.project.domain.Project;
import ai.researchworkspace.project.domain.ProjectHeader;
import ai.researchworkspace.project.domain.ProjectCounts;
import ai.researchworkspace.project.domain.ProjectErrorCodes;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.repository.ProjectRepository;
import java.time.Duration;
import java.time.Instant;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Project lifecycle (blueprint Ch.20.4, Ch.17.8-17.9). Authorisation always goes through {@link ProjectAccess}. */
@Service
public class ProjectService {
    /** Owned, non-deleted projects per user (open decision O-5 leaves quotas undecided; PROGRESS.md A9). */
    public static final int MAX_OWNED_PROJECTS = 100;
    /** Recovery window before the purge job hard-deletes (Ch.17.8). */
    public static final Duration DELETION_GRACE = Duration.ofDays(30);

    /** Fields to change; {@code null} leaves a field unchanged, an empty string clears an optional field. */
    public record ProjectPatch(String name, String researchTopic, String researchDomain, String description) {}

    public record ProjectDetails(Project project, ProjectCounts counts) {}

    public record Deletion(Project.Status status, Instant purgeAfter) {}

    private final ProjectRepository projects;
    private final ProjectAccess access;
    private final AuditService audit;

    public ProjectService(ProjectRepository projects, ProjectAccess access, AuditService audit) {
        this.projects = projects;
        this.access = access;
        this.audit = audit;
    }

    /** Creates the project and its OWNER membership in one transaction (Ch.17.9 rule 1). */
    @Transactional
    public Project create(UUID userId, String name, String topic, String domain, String description) {
        String cleanName = required(name, "name", Project.NAME_MAX);
        projects.lockOwner(userId);
        if (projects.countOwned(userId) >= MAX_OWNED_PROJECTS) {
            throw ApiException.conflict(ProjectErrorCodes.PROJECT_LIMIT,
                    "You can own at most " + MAX_OWNED_PROJECTS + " projects");
        }
        UUID id = projects.insert(userId, cleanName, optional(topic, "researchTopic", Project.TOPIC_MAX),
                optional(domain, "researchDomain", Project.DOMAIN_MAX),
                optional(description, "description", Project.DESCRIPTION_MAX));
        projects.insertMember(id, userId, ProjectRole.OWNER);
        audit(userId, id, "project.create");
        return projects.findForMember(id, userId).orElseThrow();
    }

    /** The caller's projects, newest first. Without a filter: ACTIVE and ARCHIVED. */
    @Transactional(readOnly = true)
    public Page<Project> list(UUID userId, Project.Status status, String cursor, Integer limit) {
        int size = Page.limit(limit);
        Set<Project.Status> statuses = status == null
                ? EnumSet.of(Project.Status.ACTIVE, Project.Status.ARCHIVED) : EnumSet.of(status);
        List<Project> rows = projects.listForMember(userId, statuses, Cursor.decode(cursor), size);
        if (rows.size() <= size) {
            return new Page<>(rows, null);
        }
        List<Project> page = rows.subList(0, size);
        Project last = page.getLast();
        return new Page<>(page, new Cursor(last.createdAt(), last.id()).encode());
    }

    @Transactional(readOnly = true)
    public ProjectDetails get(UUID userId, UUID projectId) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        Project project = projects.findForMember(projectId, userId).orElseThrow(() -> ApiException.notFound("Project not found"));
        return new ProjectDetails(project, projects.counts(projectId));
    }

    /**
     * Editor or higher, ACTIVE project, and {@code expectedVersion} must match (412 VERSION_CONFLICT otherwise).
     * A missing version (no If-Match) is 428, checked only after authorisation so outsiders always get 404.
     */
    @Transactional
    public Project update(UUID userId, UUID projectId, Long expectedVersion, ProjectPatch patch) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        if (expectedVersion == null) {
            throw new ApiException(428, ProjectErrorCodes.PRECONDITION_REQUIRED,
                    "If-Match header with the resource version is required");
        }
        Project current = projects.findForMember(projectId, userId).orElseThrow();
        if (current.version() != expectedVersion) {
            throw versionConflict(current.version());
        }
        String name = patch.name() == null ? current.name() : required(patch.name(), "name", Project.NAME_MAX);
        String topic = patch.researchTopic() == null ? current.researchTopic()
                : optional(patch.researchTopic(), "researchTopic", Project.TOPIC_MAX);
        String domain = patch.researchDomain() == null ? current.researchDomain()
                : optional(patch.researchDomain(), "researchDomain", Project.DOMAIN_MAX);
        String description = patch.description() == null ? current.description()
                : optional(patch.description(), "description", Project.DESCRIPTION_MAX);
        if (!projects.update(projectId, expectedVersion, name, topic, domain, description)) {
            throw versionConflict(null);
        }
        audit(userId, projectId, "project.update");
        return projects.findForMember(projectId, userId).orElseThrow();
    }

    /** Owner only; refused while executions are active. Archiving an archived project is a no-op. */
    @Transactional
    public Project archive(UUID userId, UUID projectId) {
        access.require(userId, projectId, ProjectRole.OWNER);
        requireNoActiveExecutions(projectId);
        if (projects.changeStatus(projectId, Project.Status.ACTIVE, Project.Status.ARCHIVED)) {
            audit(userId, projectId, "project.archive");
        }
        return projects.findForMember(projectId, userId).orElseThrow();
    }

    @Transactional
    public Project unarchive(UUID userId, UUID projectId) {
        access.require(userId, projectId, ProjectRole.OWNER);
        if (projects.changeStatus(projectId, Project.Status.ARCHIVED, Project.Status.ACTIVE)) {
            audit(userId, projectId, "project.unarchive");
        }
        return projects.findForMember(projectId, userId).orElseThrow();
    }

    /**
     * Schedules deletion (Ch.20.4): the owner must type the exact project name. The project disappears at once for
     * every member; rows, objects and checkpoints are purged after {@link #DELETION_GRACE} (purge job: U21).
     */
    @Transactional
    public Deletion delete(UUID userId, UUID projectId, String confirmName) {
        access.require(userId, projectId, ProjectRole.OWNER);
        Project current = projects.findForMember(projectId, userId).orElseThrow();
        if (confirmName == null || !confirmName.equals(current.name())) {
            throw new ApiException(400, ProjectErrorCodes.CONFIRMATION_MISMATCH,
                    "confirmName must match the project name exactly");
        }
        requireNoActiveExecutions(projectId);
        Instant deletedAt = projects.markPendingDeletion(projectId);
        audit(userId, projectId, "project.delete");
        return new Deletion(Project.Status.PENDING_DELETION, deletedAt.plus(DELETION_GRACE));
    }

    private void requireNoActiveExecutions(UUID projectId) {
        if (projects.countActiveExecutions(projectId) > 0) {
            throw ApiException.conflict(ProjectErrorCodes.ACTIVE_EXECUTIONS,
                    "Cancel or wait for running executions first");
        }
    }

    private static ApiException versionConflict(Long current) {
        return new ApiException(412, ProjectErrorCodes.VERSION_CONFLICT,
                "The project was changed by someone else" + (current == null ? "" : "; current version is " + current));
    }

    private void audit(UUID userId, UUID projectId, String action) {
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), projectId, action, "project",
                projectId.toString(), Outcome.ALLOWED, Map.of(), null));
    }

    static String required(String value, String field, int max) {
        String v = value == null ? "" : value.strip();
        if (v.isEmpty() || v.length() > max) {
            throw ApiException.badRequest(field + " must be 1-" + max + " characters");
        }
        return v;
    }

    /** Empty after trimming means "no value" (stored as NULL). */
    static String optional(String value, String field, int max) {
        if (value == null) {
            return null;
        }
        String v = value.strip();
        if (v.length() > max) {
            throw ApiException.badRequest(field + " must be at most " + max + " characters");
        }
        return v.isEmpty() ? null : v;
    }

    /** The project header for an execution's context (Ch.8.2). The caller has checked access. */
    @Transactional(readOnly = true)
    public Optional<ProjectHeader> header(UUID projectId) {
        return projects.header(projectId);
    }

    /** True if the project has a research topic (prerequisite RESEARCH_TOPIC). The caller has checked access. */
    @Transactional(readOnly = true)
    public boolean hasResearchTopic(UUID projectId) {
        return projects.researchTopicSet(projectId);
    }
}
