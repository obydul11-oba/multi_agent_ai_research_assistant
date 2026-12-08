package ai.researchworkspace.project.repository;

import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.project.domain.Note;
import ai.researchworkspace.project.domain.NoteHit;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** Data layer for {@code project_notes}. Every statement carries {@code project_id}. */
@Repository
public class NoteRepository {
    private static final String COLUMNS =
            "id, project_id, author_id, title, body, visible_to_agents, message_ref_id, created_at, updated_at";

    private final JdbcClient jdbc;

    public NoteRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    public Note insert(UUID projectId, UUID authorId, String title, String body, boolean visible, UUID messageRefId) {
        return jdbc.sql("""
                INSERT INTO project_notes (project_id, author_id, title, body, visible_to_agents, message_ref_id)
                VALUES (:p, :a, :title, :body, :visible, :msg)
                RETURNING %s
                """.formatted(COLUMNS))
                .param("p", projectId).param("a", authorId).param("title", title).param("body", body)
                .param("visible", visible).param("msg", messageRefId)
                .query(NoteRepository::map).single();
    }

    /** True if the message exists in this project (composite FK would reject it anyway; this gives a clean 400). */
    public boolean messageExists(UUID projectId, UUID messageId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM messages WHERE project_id = :p AND id = :m)")
                .param("p", projectId).param("m", messageId).query(Boolean.class).single();
    }

    public Optional<Note> find(UUID projectId, UUID noteId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM project_notes WHERE project_id = :p AND id = :n")
                .param("p", projectId).param("n", noteId).query(NoteRepository::map).optional();
    }

    /** Keyset page ordered by updated_at DESC, id DESC; returns up to {@code limit + 1} rows. */
    public List<Note> list(UUID projectId, Cursor after, int limit) {
        String sql = "SELECT " + COLUMNS + " FROM project_notes WHERE project_id = :p"
                + (after == null ? "" : " AND (updated_at, id) < (:at, :id)")
                + " ORDER BY updated_at DESC, id DESC LIMIT :limit";
        var spec = jdbc.sql(sql).param("p", projectId).param("limit", limit + 1);
        if (after != null) {
            spec = spec.param("at", after.at().atOffset(ZoneOffset.UTC)).param("id", after.id());
        }
        return spec.query(NoteRepository::map).list();
    }

    /** Full-text search over title and body (FR-10); {@code tsquery} is a prepared tsquery text. */
    public List<NoteHit> search(UUID projectId, String tsquery, int limit) {
        return jdbc.sql("""
                SELECT n.id, n.title, ts_rank_cd(n.tsv, q) AS rank,
                       ts_headline('english', n.body, q,
                                   'MaxWords=40, MinWords=15, StartSel="", StopSel="", MaxFragments=1') AS snippet
                FROM project_notes n, cast(:q AS tsquery) q
                WHERE n.project_id = :p AND n.tsv @@ q
                ORDER BY rank DESC, n.id
                LIMIT :n
                """).param("p", projectId).param("q", tsquery).param("n", limit)
                .query((rs, i) -> new NoteHit(rs.getObject("id", UUID.class), rs.getString("title"),
                        rs.getString("snippet"), rs.getDouble("rank"))).list();
    }

    /** Notes agents may read (Ch.15.2 {@code visible_to_agents}), most recently updated first (Ch.8.2). */
    public List<Note> visibleToAgents(UUID projectId, int limit) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM project_notes WHERE project_id = :p AND visible_to_agents"
                        + " ORDER BY updated_at DESC, id DESC LIMIT :n")
                .param("p", projectId).param("n", limit).query(NoteRepository::map).list();
    }

    public Optional<Note> update(UUID projectId, UUID noteId, String title, String body, boolean visible) {
        return jdbc.sql("""
                UPDATE project_notes SET title = :title, body = :body, visible_to_agents = :visible, updated_at = now()
                WHERE project_id = :p AND id = :n
                RETURNING %s
                """.formatted(COLUMNS))
                .param("p", projectId).param("n", noteId).param("title", title).param("body", body)
                .param("visible", visible)
                .query(NoteRepository::map).optional();
    }

    public boolean delete(UUID projectId, UUID noteId) {
        return jdbc.sql("DELETE FROM project_notes WHERE project_id = :p AND id = :n")
                .param("p", projectId).param("n", noteId).update() == 1;
    }

    static Note map(ResultSet rs, int row) throws SQLException {
        return new Note(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getObject("author_id", UUID.class),
                rs.getString("title"),
                rs.getString("body"),
                rs.getBoolean("visible_to_agents"),
                rs.getObject("message_ref_id", UUID.class),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
