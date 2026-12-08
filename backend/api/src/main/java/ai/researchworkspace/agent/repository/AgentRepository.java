package ai.researchworkspace.agent.repository;

import ai.researchworkspace.agent.domain.AgentManifest;
import ai.researchworkspace.agent.domain.AgentRuntimeVersion;
import ai.researchworkspace.agent.domain.AgentView;
import java.sql.Array;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/** Data layer for {@code agents}, {@code agent_versions}, {@code agent_version_capabilities}, {@code agent_tools}. */
@Repository
public class AgentRepository {
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};
    private static final TypeReference<Map<String, Integer>> INT_MAP = new TypeReference<>() {};
    private static final TypeReference<List<Map<String, Object>>> LIST = new TypeReference<>() {};

    /** A published version's identity, for the immutability check. */
    public record VersionRef(UUID id, String manifestSha256) {}

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public AgentRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    public void upsertAgent(String id, String name, String description) {
        jdbc.sql("""
                INSERT INTO agents (id, name, description) VALUES (:id, :name, :description)
                ON CONFLICT (id) DO UPDATE SET name = EXCLUDED.name, description = EXCLUDED.description,
                    updated_at = now()
                WHERE (agents.name, agents.description) IS DISTINCT FROM (EXCLUDED.name, EXCLUDED.description)
                """).param("id", id).param("name", name).param("description", description).update();
    }

    public Optional<VersionRef> findVersion(String agentId, String version) {
        return jdbc.sql("SELECT id, manifest_sha256 FROM agent_versions WHERE agent_id = :a AND version = :v")
                .param("a", agentId).param("v", version)
                .query((rs, i) -> new VersionRef(rs.getObject("id", UUID.class), rs.getString("manifest_sha256")))
                .optional();
    }

    /** Inserts an immutable PUBLISHED version with its capabilities and tool grants. */
    public UUID insertVersion(AgentManifest m) {
        UUID id = jdbc.sql("""
                INSERT INTO agent_versions (agent_id, version, status, role, instructions, input_schema,
                    output_schema, model_config, execution_config, prerequisites, manifest_sha256, task_types,
                    published_at)
                VALUES (:a, :v, 'PUBLISHED', :role, :instructions, cast(:in AS jsonb), cast(:out AS jsonb),
                    cast(:model AS jsonb), cast(:exec AS jsonb), cast(:prereq AS jsonb), :sha,
                    cast(:taskTypes AS text[]), now())
                RETURNING id
                """)
                .param("a", m.id()).param("v", m.version()).param("role", m.role())
                .param("instructions", m.instructions())
                .param("in", json.writeValueAsString(m.inputSchema()))
                .param("out", json.writeValueAsString(m.outputSchema()))
                .param("model", json.writeValueAsString(m.model()))
                .param("exec", json.writeValueAsString(m.execution()))
                .param("prereq", json.writeValueAsString(m.prerequisites() == null ? List.of() : m.prerequisites()))
                .param("sha", m.manifestSha256())
                .param("taskTypes", "{" + String.join(",", m.taskTypes()) + "}")
                .query(UUID.class).single();
        for (String capability : m.capabilities()) {
            jdbc.sql("INSERT INTO agent_version_capabilities (agent_version_id, capability) VALUES (:v, :c)")
                    .param("v", id).param("c", capability).update();
        }
        m.tools().forEach((tool, max) -> jdbc.sql(
                        "INSERT INTO agent_tools (agent_version_id, tool_id, max_calls) VALUES (:v, :t, :n)")
                .param("v", id).param("t", tool).param("n", max).update());
        return id;
    }

    /** Makes {@code versionId} current and enables the agent. Returns false if the version is not this agent's. */
    public boolean activate(String agentId, UUID versionId) {
        return jdbc.sql("""
                UPDATE agents SET current_version_id = :v, enabled = true, updated_at = now()
                WHERE id = :a AND EXISTS (SELECT 1 FROM agent_versions WHERE id = :v AND agent_id = :a
                                          AND status = 'PUBLISHED')
                """).param("a", agentId).param("v", versionId).update() == 1;
    }

    public Optional<UUID> currentVersionId(String agentId) {
        return jdbc.sql("SELECT current_version_id FROM agents WHERE id = :a")
                .param("a", agentId).query((rs, i) -> Optional.ofNullable(rs.getObject(1, UUID.class)))
                .optional().flatMap(o -> o);
    }

    public boolean exists(String agentId) {
        return jdbc.sql("SELECT EXISTS (SELECT 1 FROM agents WHERE id = :a)").param("a", agentId)
                .query(Boolean.class).single();
    }

    public void setEnabled(String agentId, boolean enabled) {
        jdbc.sql("UPDATE agents SET enabled = :e, updated_at = now() WHERE id = :a")
                .param("a", agentId).param("e", enabled).update();
    }

    /** Every enabled agent at its current PUBLISHED version, ordered by id. */
    public List<AgentView> enabledCatalog() {
        return jdbc.sql("""
                SELECT a.id, a.name, a.description, v.id AS version_id, v.version, v.task_types, v.prerequisites,
                       v.input_schema,
                       ARRAY(SELECT c.capability FROM agent_version_capabilities c
                             WHERE c.agent_version_id = v.id ORDER BY c.capability) AS capabilities,
                       (SELECT coalesce(jsonb_object_agg(t.tool_id, t.max_calls), '{}'::jsonb)
                        FROM agent_tools t WHERE t.agent_version_id = v.id) AS tools
                FROM agents a JOIN agent_versions v ON v.id = a.current_version_id
                WHERE a.enabled AND v.status = 'PUBLISHED'
                ORDER BY a.id
                """).query(this::view).list();
    }

    /** A version by id, whatever its agent's current version or enablement (running executions keep theirs). */
    public Optional<AgentRuntimeVersion> runtimeVersion(UUID versionId) {
        return jdbc.sql("""
                SELECT v.agent_id, v.version, v.id, v.manifest_sha256, v.input_schema, v.output_schema,
                       v.execution_config, v.prerequisites, v.task_types,
                       (SELECT coalesce(jsonb_object_agg(t.tool_id, t.max_calls), '{}'::jsonb)
                        FROM agent_tools t WHERE t.agent_version_id = v.id) AS tools
                FROM agent_versions v WHERE v.id = :v
                """).param("v", versionId)
                .query((rs, i) -> new AgentRuntimeVersion(
                        rs.getString("agent_id"), rs.getString("version"), rs.getObject("id", UUID.class),
                        rs.getString("manifest_sha256"),
                        json.readValue(rs.getString("input_schema"), MAP),
                        json.readValue(rs.getString("output_schema"), MAP),
                        json.readValue(rs.getString("execution_config"), MAP),
                        json.readValue(rs.getString("tools"), INT_MAP),
                        json.readValue(rs.getString("prerequisites"), LIST),
                        rs.getArray("task_types") == null ? List.of()
                                : List.of((String[]) rs.getArray("task_types").getArray())))
                .optional();
    }

    private AgentView view(ResultSet rs, int row) throws SQLException {
        return new AgentView(
                rs.getString("id"),
                rs.getString("name"),
                rs.getString("description"),
                rs.getString("version"),
                rs.getObject("version_id", UUID.class),
                strings(rs.getArray("capabilities")),
                strings(rs.getArray("task_types")),
                json.readValue(rs.getString("tools"), INT_MAP),
                json.readValue(rs.getString("prerequisites"), LIST),
                json.readValue(rs.getString("input_schema"), MAP));
    }

    private static List<String> strings(Array array) throws SQLException {
        return array == null ? List.of() : Arrays.asList((String[]) array.getArray());
    }
}
