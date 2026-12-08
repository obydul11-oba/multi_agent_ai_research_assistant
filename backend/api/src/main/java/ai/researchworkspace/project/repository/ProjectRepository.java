package ai.researchworkspace.project.repository;

import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.project.domain.Project;
import ai.researchworkspace.project.domain.ProjectHeader;
import ai.researchworkspace.project.domain.ProjectCounts;
import ai.researchworkspace.project.domain.ProjectRole;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Timestamp;
import java.time.ZoneOffset;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/**
 * Data layer for {@code projects} and {@code project_members}. Every read is filtered by membership, and
 * soft-deleted projects ({@code deleted_at IS NOT NULL}) are invisible (Ch.17.9).
 */
@Repository
public class ProjectRepository {
    private static final String SELECT = """
            SELECT p.id, p.owner_id, p.name, p.research_topic, p.research_domain, p.description, p.status,
                   p.version, p.created_at, p.updated_at, m.role
            FROM projects p JOIN project_members m ON m.project_id = p.id AND m.user_id = :user
            WHERE p.deleted_at IS NULL
            """;

    /** Membership seen by the access guard. */
    public record Membership(ProjectRole role, Project.Status status) {}

    private final JdbcClient jdbc;

    public ProjectRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Serialises project creation per owner (closes the count-then-insert race on the project limit). */
    public void lockOwner(UUID ownerId) {
        jdbc.sql("SELECT pg_advisory_xact_lock(hashtextextended(:k, 0))")
                .param("k", "project-owner:" + ownerId).query().singleRow();
    }

    public long countOwned(UUID ownerId) {
        return jdbc.sql("SELECT count(*) FROM projects WHERE owner_id = :o AND deleted_at IS NULL")
                .param("o", ownerId).query(Long.class).single();
    }

    public UUID insert(UUID ownerId, String name, String topic, String domain, String description) {
        return jdbc.sql("""
                INSERT INTO projects (owner_id, name, research_topic, research_domain, description)
                VALUES (:o, :name, :topic, :domain, :description) RETURNING id
                """)
                .param("o", ownerId).param("name", name).param("topic", topic)
                .param("domain", domain).param("description", description)
                .query(UUID.class).single();
    }

    public void insertMember(UUID projectId, UUID userId, ProjectRole role) {
        jdbc.sql("INSERT INTO project_members (project_id, user_id, role) VALUES (:p, :u, :r)")
                .param("p", projectId).param("u", userId).param("r", role.name()).update();
    }

    public Optional<Membership> membership(UUID projectId, UUID userId) {
        return jdbc.sql("""
                SELECT m.role, p.status FROM project_members m
                JOIN projects p ON p.id = m.project_id AND p.deleted_at IS NULL
                WHERE m.project_id = :p AND m.user_id = :u
                """)
                .param("p", projectId).param("u", userId)
                .query((rs, i) -> new Membership(ProjectRole.valueOf(rs.getString("role")),
                        Project.Status.valueOf(rs.getString("status"))))
                .optional();
    }

    /** Name, topic, domain and description of a project that is not deleted; no membership check. */
    public Optional<ProjectHeader> header(UUID projectId) {
        return jdbc.sql("""
                SELECT name, research_topic, research_domain, description FROM projects
                WHERE id = :p AND deleted_at IS NULL
                """).param("p", projectId)
                .query((rs, i) -> new ProjectHeader(rs.getString("name"), rs.getString("research_topic"),
                        rs.getString("research_domain"), rs.getString("description")))
                .optional();
    }

    public Optional<Project> findForMember(UUID projectId, UUID userId) {
        return jdbc.sql(SELECT + " AND p.id = :p")
                .param("user", userId).param("p", projectId).query(ProjectRepository::map).optional();
    }

    /** Keyset page ordered by created_at DESC, id DESC; returns up to {@code limit + 1} rows to detect a next page. */
    public List<Project> listForMember(UUID userId, Set<Project.Status> statuses, Cursor after, int limit) {
        String sql = SELECT + " AND p.status IN (:statuses)"
                + (after == null ? "" : " AND (p.created_at, p.id) < (:at, :id)")
                + " ORDER BY p.created_at DESC, p.id DESC LIMIT :limit";
        var spec = jdbc.sql(sql).param("user", userId)
                .param("statuses", statuses.stream().map(Enum::name).toList())
                .param("limit", limit + 1);
        if (after != null) {
            spec = spec.param("at", after.at().atOffset(ZoneOffset.UTC)).param("id", after.id());
        }
        return spec.query(ProjectRepository::map).list();
    }

    /** Optimistic update guarded by {@code version}; returns false if the version no longer matches. */
    public boolean update(UUID projectId, long expectedVersion, String name, String topic, String domain,
                          String description) {
        return jdbc.sql("""
                UPDATE projects SET name = :name, research_topic = :topic, research_domain = :domain,
                       description = :description, version = version + 1, updated_at = now()
                WHERE id = :p AND version = :v AND deleted_at IS NULL
                """)
                .param("p", projectId).param("v", expectedVersion).param("name", name).param("topic", topic)
                .param("domain", domain).param("description", description)
                .update() == 1;
    }

    /** Moves status {@code from -> to}; returns false if the project was not in {@code from}. */
    public boolean changeStatus(UUID projectId, Project.Status from, Project.Status to) {
        return jdbc.sql("""
                UPDATE projects SET status = :to, version = version + 1, updated_at = now()
                WHERE id = :p AND status = :from AND deleted_at IS NULL
                """)
                .param("p", projectId).param("from", from.name()).param("to", to.name()).update() == 1;
    }

    /** One project past its recovery window, locked and skipped by concurrent purge passes (Ch.17.8). */
    public java.util.Optional<UUID> lockPurgeable(Instant deletedBefore) {
        return jdbc.sql("""
                SELECT id FROM projects
                WHERE deleted_at IS NOT NULL AND deleted_at < :cutoff
                ORDER BY deleted_at LIMIT 1 FOR UPDATE SKIP LOCKED
                """).param("cutoff", Timestamp.from(deletedBefore)).query(UUID.class).optional();
    }

    /** Hard delete; every project table cascades from {@code projects} (V1 foreign keys). */
    public void hardDelete(UUID projectId) {
        jdbc.sql("DELETE FROM projects WHERE id = :p AND deleted_at IS NOT NULL").param("p", projectId).update();
    }

    /** Soft delete; the purge job hard-deletes after the recovery window (Ch.17.8). Returns the deletion time. */
    public Instant markPendingDeletion(UUID projectId) {
        return jdbc.sql("""
                UPDATE projects SET status = 'PENDING_DELETION', deleted_at = now(), version = version + 1,
                       updated_at = now()
                WHERE id = :p AND deleted_at IS NULL RETURNING deleted_at
                """)
                .param("p", projectId).query(Timestamp.class).single().toInstant();
    }

    /**
     * Non-terminal executions in the project. Read-only aggregate over the execution module's table; see
     * PROGRESS.md A10.
     */
    public long countActiveExecutions(UUID projectId) {
        return jdbc.sql("""
                SELECT count(*) FROM agent_executions
                WHERE project_id = :p AND status IN ('CREATED','QUEUED','RUNNING','WAITING_FOR_USER')
                """).param("p", projectId).query(Long.class).single();
    }

    public boolean researchTopicSet(UUID projectId) {
        return jdbc.sql("SELECT coalesce(btrim(research_topic), '') <> '' FROM projects WHERE id = :p")
                .param("p", projectId).query(Boolean.class).optional().orElse(false);
    }

    /** Read-only counters across project-scoped tables (PROGRESS.md A10). */
    public ProjectCounts counts(UUID projectId) {
        return jdbc.sql("""
                SELECT
                  (SELECT count(*) FROM documents d WHERE d.project_id = :p AND d.deleted_at IS NULL) AS documents,
                  (SELECT count(*) FROM research_findings f
                    WHERE f.project_id = :p AND f.review_status = 'APPROVED') AS approved,
                  (SELECT count(*) FROM project_sources s
                    WHERE s.project_id = :p AND s.inclusion <> 'EXCLUDED') AS sources,
                  (SELECT count(*) FROM project_notes n WHERE n.project_id = :p) AS notes
                """)
                .param("p", projectId)
                .query((rs, i) -> new ProjectCounts(rs.getLong("documents"), rs.getLong("approved"),
                        rs.getLong("sources"), rs.getLong("notes")))
                .single();
    }

    static Project map(ResultSet rs, int row) throws SQLException {
        return new Project(
                rs.getObject("id", UUID.class),
                rs.getObject("owner_id", UUID.class),
                rs.getString("name"),
                rs.getString("research_topic"),
                rs.getString("research_domain"),
                rs.getString("description"),
                Project.Status.valueOf(rs.getString("status")),
                rs.getLong("version"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant(),
                ProjectRole.valueOf(rs.getString("role")));
    }
}
