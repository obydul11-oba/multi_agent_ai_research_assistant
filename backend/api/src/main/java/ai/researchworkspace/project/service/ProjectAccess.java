package ai.researchworkspace.project.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.domain.ErrorCodes;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.project.domain.Project;
import ai.researchworkspace.project.domain.ProjectErrorCodes;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.repository.ProjectRepository;
import ai.researchworkspace.project.repository.ProjectRepository.Membership;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Single authorisation entry point for everything that lives inside a project (blueprint Ch.15.7 layer 1,
 * Appendix D). Every project route calls it before touching data.
 *
 * <ul>
 *   <li>Not a member, or the project is soft-deleted: <b>404</b> {@code NOT_FOUND}. Never 403: do not confirm that
 *       another user's project exists (Ch.20.1 "objects of other users return 404").</li>
 *   <li>Member with too low a role: <b>403</b> {@code INSUFFICIENT_ROLE}.</li>
 *   <li>{@link #requireActive}: additionally <b>409</b> {@code PROJECT_ARCHIVED} unless the project is ACTIVE.</li>
 * </ul>
 * Denials are written to {@code audit_log} in their own transaction, so they survive the caller's rollback.
 */
@Service
public class ProjectAccess {
    private final ProjectRepository projects;
    private final AuditService audit;

    public ProjectAccess(ProjectRepository projects, AuditService audit) {
        this.projects = projects;
        this.audit = audit;
    }

    /** Requires membership with at least {@code minimum}; returns the caller's role. Allowed on archived projects. */
    public ProjectRole require(UUID userId, UUID projectId, ProjectRole minimum) {
        return check(userId, projectId, minimum).role();
    }

    /** As {@link #require}, and the project must be ACTIVE (archived projects are read-only, Ch.20.4). */
    public ProjectRole requireActive(UUID userId, UUID projectId, ProjectRole minimum) {
        Membership m = check(userId, projectId, minimum);
        if (m.status() != Project.Status.ACTIVE) {
            throw ApiException.conflict(ProjectErrorCodes.PROJECT_ARCHIVED, "The project is archived and read-only");
        }
        return m.role();
    }

    private Membership check(UUID userId, UUID projectId, ProjectRole minimum) {
        Membership m = projects.membership(projectId, userId).orElse(null);
        if (m == null) {
            deny(userId, projectId, "not_member", minimum);
            throw ApiException.notFound("Project not found");
        }
        if (!m.role().atLeast(minimum)) {
            deny(userId, projectId, "role_" + m.role().name().toLowerCase(), minimum);
            throw new ApiException(403, ErrorCodes.INSUFFICIENT_ROLE, "Requires role " + minimum);
        }
        return m;
    }

    private void deny(UUID userId, UUID projectId, String reason, ProjectRole minimum) {
        audit.recordIndependently(new AuditEvent(ActorType.USER, userId.toString(), null, "project.access",
                "project", projectId.toString(), Outcome.DENIED,
                Map.of("reason", reason, "required", minimum.name()), null));
    }
}
