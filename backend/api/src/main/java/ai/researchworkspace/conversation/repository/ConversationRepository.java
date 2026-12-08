package ai.researchworkspace.conversation.repository;

import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.conversation.domain.Conversation;
import ai.researchworkspace.conversation.domain.Message;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Data layer for {@code conversations} and {@code messages}. */
@Repository
public class ConversationRepository {
    private static final TypeReference<List<Map<String, Object>>> LIST = new TypeReference<>() {};
    private static final String COLUMNS = """
            c.id, c.project_id, c.created_by, c.agent_id, c.title, c.summary, c.created_at, c.updated_at,
            (SELECT count(*) FROM messages m WHERE m.conversation_id = c.id) AS message_count""";
    private static final String MESSAGE_COLUMNS =
            "id, conversation_id, seq, author_type, author_user_id, content, attachments, execution_id, created_at";

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ConversationRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public Conversation insert(UUID projectId, UUID userId, String agentId, String title) {
        UUID id = jdbc.sql("""
                INSERT INTO conversations (project_id, created_by, agent_id, title) VALUES (:p, :u, :a, :t)
                RETURNING id
                """).param("p", projectId).param("u", userId).param("a", agentId).param("t", title)
                .query(UUID.class).single();
        return find(id).orElseThrow();
    }

    /** By id alone: the caller checks project access with the returned project id. */
    public Optional<Conversation> find(UUID conversationId) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM conversations c WHERE c.id = :id")
                .param("id", conversationId).query(ConversationRepository::map).optional();
    }

    /** The user's own threads in a project, keyset by updated_at DESC, id DESC; up to {@code limit + 1} rows. */
    public List<Conversation> listOwn(UUID projectId, UUID userId, Cursor after, int limit) {
        String sql = "SELECT " + COLUMNS + " FROM conversations c WHERE c.project_id = :p AND c.created_by = :u"
                + (after == null ? "" : " AND (c.updated_at, c.id) < (:at, :id)")
                + " ORDER BY c.updated_at DESC, c.id DESC LIMIT :limit";
        var spec = jdbc.sql(sql).param("p", projectId).param("u", userId).param("limit", limit + 1);
        if (after != null) {
            spec = spec.param("at", after.at().atOffset(ZoneOffset.UTC)).param("id", after.id());
        }
        return spec.query(ConversationRepository::map).list();
    }

    /** Messages with seq greater than {@code afterSeq}, ascending; up to {@code limit + 1} rows. */
    public List<Message> messages(UUID conversationId, long afterSeq, int limit) {
        return jdbc.sql("SELECT " + MESSAGE_COLUMNS + " FROM messages WHERE conversation_id = :c AND seq > :after"
                        + " ORDER BY seq LIMIT :limit")
                .param("c", conversationId).param("after", afterSeq).param("limit", limit + 1)
                .query(this::mapMessage).list();
    }

    /** Rolling summary and the last seq it covers (Ch.8.2). */
    public Optional<Map.Entry<String, Long>> summary(UUID conversationId) {
        return jdbc.sql("SELECT summary, summary_through_seq FROM conversations WHERE id = :c")
                .param("c", conversationId)
                .query((rs, i) -> Map.entry(rs.getString("summary") == null ? "" : rs.getString("summary"),
                        rs.getLong("summary_through_seq")))
                .optional();
    }

    /** The last {@code n} messages, ascending. */
    public List<Message> lastMessages(UUID conversationId, int n) {
        List<Message> out = new ArrayList<>(jdbc.sql("SELECT " + MESSAGE_COLUMNS
                        + " FROM messages WHERE conversation_id = :c ORDER BY seq DESC LIMIT :n")
                .param("c", conversationId).param("n", n).query(this::mapMessage).list());
        Collections.reverse(out);
        return out;
    }

    /** Messages with {@code afterSeq < seq < beforeSeq}, ascending, at most {@code limit}. */
    public List<Message> between(UUID conversationId, long afterSeq, long beforeSeq, int limit) {
        return jdbc.sql("SELECT " + MESSAGE_COLUMNS + " FROM messages WHERE conversation_id = :c AND seq > :after"
                        + " AND seq < :before ORDER BY seq LIMIT :limit")
                .param("c", conversationId).param("after", afterSeq).param("before", beforeSeq)
                .param("limit", limit).query(this::mapMessage).list();
    }

    /** Moves the summary forward only: an older or equal {@code throughSeq} changes nothing. */
    public boolean saveSummary(UUID conversationId, long throughSeq, String summary) {
        return jdbc.sql("""
                UPDATE conversations SET summary = :s, summary_through_seq = :t
                WHERE id = :c AND summary_through_seq < :t
                  AND :t <= (SELECT coalesce(max(seq), 0) FROM messages WHERE conversation_id = :c)
                """).param("c", conversationId).param("s", summary).param("t", throughSeq).update() == 1;
    }

    /** Appends a message with the next seq; the conversation row lock serialises concurrent appends. */
    public Message append(UUID projectId, UUID conversationId, Message.AuthorType author, UUID authorUserId,
                          String content, List<Map<String, Object>> attachments, UUID executionId) {
        jdbc.sql("SELECT id FROM conversations WHERE id = :c FOR UPDATE").param("c", conversationId)
                .query(UUID.class).single();
        Message m = jdbc.sql("""
                INSERT INTO messages (project_id, conversation_id, seq, author_type, author_user_id, content,
                    attachments, execution_id)
                VALUES (:p, :c, (SELECT coalesce(max(seq), 0) + 1 FROM messages WHERE conversation_id = :c),
                    :author, :user, :content, cast(:att AS jsonb), :exec)
                RETURNING %s
                """.formatted(MESSAGE_COLUMNS))
                .param("p", projectId).param("c", conversationId).param("author", author.name())
                .param("user", authorUserId).param("content", content)
                .param("att", json.writeValueAsString(attachments)).param("exec", executionId)
                .query(this::mapMessage).single();
        jdbc.sql("UPDATE conversations SET updated_at = now() WHERE id = :c").param("c", conversationId).update();
        return m;
    }

    static Conversation map(ResultSet rs, int row) throws SQLException {
        return new Conversation(
                rs.getObject("id", UUID.class),
                rs.getObject("project_id", UUID.class),
                rs.getObject("created_by", UUID.class),
                rs.getString("agent_id"),
                rs.getString("title"),
                rs.getString("summary"),
                rs.getLong("message_count"),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }

    private Message mapMessage(ResultSet rs, int row) throws SQLException {
        return new Message(
                rs.getObject("id", UUID.class),
                rs.getObject("conversation_id", UUID.class),
                rs.getLong("seq"),
                Message.AuthorType.valueOf(rs.getString("author_type")),
                rs.getObject("author_user_id", UUID.class),
                rs.getString("content"),
                json.readValue(rs.getString("attachments"), LIST),
                rs.getObject("execution_id", UUID.class),
                rs.getTimestamp("created_at").toInstant());
    }
}
