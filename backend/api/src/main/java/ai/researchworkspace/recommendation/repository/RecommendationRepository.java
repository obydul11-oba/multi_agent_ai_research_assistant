package ai.researchworkspace.recommendation.repository;

import ai.researchworkspace.agent.domain.IntentCall;
import ai.researchworkspace.recommendation.domain.Recommendation;
import ai.researchworkspace.recommendation.domain.RecommendationPlanner;
import ai.researchworkspace.recommendation.domain.RecommendationRequest;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** {@code recommendation_requests} and {@code recommendations} (Ch.10, Ch.17), plus the analyzer's {@code llm_usage}. */
@Repository
public class RecommendationRepository {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final TypeReference<List<Map<String, Object>>> LIST = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public RecommendationRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void insertRequest(UUID id, UUID projectId, UUID userId, String text, Map<String, Object> intent,
                              String analyzerMode, String scoringVersion) {
        jdbc.sql("""
                INSERT INTO recommendation_requests (id, project_id, user_id, request_text, intent, analyzer_mode,
                    scoring_version)
                VALUES (:id, :p, :u, :t, cast(:i AS jsonb), :m, :v)
                """).param("id", id).param("p", projectId).param("u", userId).param("t", text)
                .param("i", json.writeValueAsString(intent)).param("m", analyzerMode).param("v", scoringVersion)
                .update();
    }

    public UUID insertItem(UUID projectId, UUID requestId, RecommendationPlanner.Planned p) {
        return jdbc.sql("""
                INSERT INTO recommendations (project_id, request_id, agent_id, agent_version_id, rank, score,
                    match_band, score_components, reason, missing_prerequisites)
                VALUES (:p, :r, :a, :v, :rank, :score, :band, cast(:c AS jsonb), :reason, cast(:m AS jsonb))
                RETURNING id
                """).param("p", projectId).param("r", requestId).param("a", p.agent().agentId())
                .param("v", p.agent().versionId()).param("rank", p.rank())
                .param("score", BigDecimal.valueOf(p.ranked().score()).setScale(4, RoundingMode.HALF_UP))
                .param("band", p.ranked().band()).param("c", json.writeValueAsString(p.components()))
                .param("reason", p.reason()).param("m", json.writeValueAsString(p.missingPrerequisites()))
                .query(UUID.class).single();
    }

    public Optional<RecommendationRequest> findRequest(UUID projectId, UUID requestId) {
        return jdbc.sql("""
                SELECT id, project_id, user_id, request_text, intent, analyzer_mode, scoring_version, created_at
                FROM recommendation_requests WHERE project_id = :p AND id = :r
                """).param("p", projectId).param("r", requestId).query(this::request).optional();
    }

    public List<Recommendation> items(UUID requestId) {
        return jdbc.sql("""
                SELECT r.id, r.request_id, r.agent_id, r.agent_version_id, v.version, r.rank, r.score, r.match_band,
                       r.score_components, r.reason, r.missing_prerequisites, r.user_decision, r.decided_at
                FROM recommendations r JOIN agent_versions v ON v.id = r.agent_version_id
                WHERE r.request_id = :r ORDER BY r.rank
                """).param("r", requestId).query(this::item).list();
    }

    /** The item's decision, locked for update; empty if the item is not in this request of this project. */
    public Optional<String> lockDecision(UUID projectId, UUID requestId, UUID itemId) {
        return jdbc.sql("""
                SELECT user_decision FROM recommendations
                WHERE project_id = :p AND request_id = :r AND id = :i FOR UPDATE
                """).param("p", projectId).param("r", requestId).param("i", itemId).query(String.class).optional();
    }

    public void dismiss(UUID itemId) {
        jdbc.sql("""
                UPDATE recommendations SET user_decision = 'DISMISSED', decided_at = now()
                WHERE id = :i AND user_decision = 'PENDING'
                """).param("i", itemId).update();
    }

    /** The analyzer's model call, charged to the requesting user (Workflow B "Database changes": llm_usage). */
    public void insertUsage(UUID userId, String purpose, IntentCall.Usage u) {
        jdbc.sql("""
                INSERT INTO llm_usage (execution_id, user_id, purpose, provider, model, input_tokens, cached_tokens,
                    output_tokens, cost_micro_usd, latency_ms)
                VALUES (NULL, :u, :purpose, :provider, :model, :in, 0, :out, 0, :latency)
                """).param("u", userId).param("purpose", purpose).param("provider", u.provider())
                .param("model", u.model()).param("in", Math.max(0, u.inputTokens()))
                .param("out", Math.max(0, u.outputTokens())).param("latency", Math.max(0, u.latencyMs())).update();
    }

    private RecommendationRequest request(ResultSet rs, int row) throws SQLException {
        String intent = rs.getString("intent");
        return new RecommendationRequest(rs.getObject("id", UUID.class), rs.getObject("project_id", UUID.class),
                rs.getObject("user_id", UUID.class), rs.getString("request_text"),
                intent == null ? null : json.readValue(intent, MAP), rs.getString("analyzer_mode"),
                rs.getString("scoring_version"), instant(rs, "created_at"));
    }

    private Recommendation item(ResultSet rs, int row) throws SQLException {
        return new Recommendation(rs.getObject("id", UUID.class), rs.getObject("request_id", UUID.class),
                rs.getString("agent_id"), rs.getObject("agent_version_id", UUID.class), rs.getString("version"),
                rs.getInt("rank"), rs.getBigDecimal("score"), rs.getString("match_band"),
                json.readValue(rs.getString("score_components"), MAP), rs.getString("reason"),
                json.readValue(rs.getString("missing_prerequisites"), LIST), rs.getString("user_decision"),
                instant(rs, "decided_at"));
    }

    private static Instant instant(ResultSet rs, String column) throws SQLException {
        OffsetDateTime t = rs.getObject(column, OffsetDateTime.class);
        return t == null ? null : t.toInstant();
    }
}
