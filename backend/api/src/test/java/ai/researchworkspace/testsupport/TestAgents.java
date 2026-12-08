package ai.researchworkspace.testsupport;

import ai.researchworkspace.agent.service.AgentCatalogService;
import java.nio.charset.StandardCharsets;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;

/**
 * Seeds test agents directly in the catalog tables, independent of the real catalog other tests publish.
 * {@code test-review} uses the Literature Review contract schemas, one tool grant ({@code test_search}) and the
 * prerequisite "1 ready document"; {@code test-off} exists but is disabled.
 */
public final class TestAgents {
    public static final String AGENT = "test-review";
    public static final String DISABLED = "test-off";
    public static final String TOOL = "test_search";

    public static void seed(JdbcClient jdbc, AgentCatalogService catalog) {
        jdbc.sql("""
                INSERT INTO tools (id, name, description, version, side_effect, input_schema, output_schema,
                    timeout_ms, rate_limit_per_min, enabled)
                VALUES (:t, 'Test search', 'test', '1.0.0', 'READ_PROJECT', '{}', '{}', 20000, 60, true)
                ON CONFLICT (id) DO UPDATE SET enabled = true
                """).param("t", TOOL).update();
        version(jdbc, AGENT, true);
        version(jdbc, DISABLED, false);
        catalog.invalidate();
    }

    private static void version(JdbcClient jdbc, String agentId, boolean enabled) {
        jdbc.sql("INSERT INTO agents (id, name, description) VALUES (:a, :a, 'test agent') ON CONFLICT (id) DO NOTHING")
                .param("a", agentId).update();
        UUID v = jdbc.sql("SELECT id FROM agent_versions WHERE agent_id = :a AND version = '1.0.0'")
                .param("a", agentId).query(UUID.class).optional().orElseGet(() -> jdbc.sql("""
                        INSERT INTO agent_versions (agent_id, version, status, role, instructions, input_schema,
                            output_schema, model_config, execution_config, prerequisites, manifest_sha256,
                            published_at)
                        VALUES (:a, '1.0.0', 'PUBLISHED', 'tester', 'test', cast(:in AS jsonb), cast(:out AS jsonb),
                            '{"model_alias":"fast"}',
                            '{"timeout_s":600,"max_attempts":3,"token_budget":250000}',
                            '[{"type":"READY_DOCUMENTS","minimum":1,"severity":"REQUIRED"}]',
                            repeat('a', 64), now())
                        RETURNING id
                        """).param("a", agentId)
                        .param("in", read("contracts/agents/literature-review/1/input.schema.json"))
                        .param("out", read("contracts/agents/literature-review/1/output.schema.json"))
                        .query(UUID.class).single());
        jdbc.sql("""
                INSERT INTO agent_tools (agent_version_id, tool_id, max_calls) VALUES (:v, :t, 10)
                ON CONFLICT DO NOTHING
                """).param("v", v).param("t", TOOL).update();
        jdbc.sql("UPDATE agents SET current_version_id = :v, enabled = :e WHERE id = :a")
                .param("v", v).param("e", enabled).param("a", agentId).update();
    }

    /**
     * An enabled agent with the given capabilities, task types and prerequisites (JSON), on the Literature Review
     * contract schemas. Created once per id; later calls re-enable it.
     */
    public static void agent(JdbcClient jdbc, AgentCatalogService catalog, String agentId, String description,
                             java.util.List<String> capabilities, java.util.List<String> taskTypes,
                             String prerequisites) {
        agent(jdbc, catalog, agentId, description, capabilities, taskTypes, prerequisites, "literature-review");
    }

    /** As above, on the contract schemas of {@code contract} (e.g. {@code research-discovery}). */
    public static void agent(JdbcClient jdbc, AgentCatalogService catalog, String agentId, String description,
                             java.util.List<String> capabilities, java.util.List<String> taskTypes,
                             String prerequisites, String contract) {
        jdbc.sql("INSERT INTO agents (id, name, description) VALUES (:a, :a, :d) ON CONFLICT (id) DO NOTHING")
                .param("a", agentId).param("d", description).update();
        UUID v = jdbc.sql("SELECT id FROM agent_versions WHERE agent_id = :a AND version = '1.0.0'")
                .param("a", agentId).query(UUID.class).optional().orElseGet(() -> {
                    UUID id = jdbc.sql("""
                            INSERT INTO agent_versions (agent_id, version, status, role, instructions, input_schema,
                                output_schema, model_config, execution_config, prerequisites, manifest_sha256,
                                task_types, published_at)
                            VALUES (:a, '1.0.0', 'PUBLISHED', 'tester', 'test', cast(:in AS jsonb),
                                cast(:out AS jsonb), '{"model_alias":"fast"}',
                                '{"timeout_s":600,"max_attempts":3,"token_budget":250000}', cast(:pre AS jsonb),
                                repeat('c', 64), cast(:types AS text[]), now())
                            RETURNING id
                            """).param("a", agentId)
                            .param("in", read("contracts/agents/" + contract + "/1/input.schema.json"))
                            .param("out", read("contracts/agents/" + contract + "/1/output.schema.json"))
                            .param("pre", prerequisites).param("types", "{" + String.join(",", taskTypes) + "}")
                            .query(UUID.class).single();
                    for (String c : capabilities) {
                        jdbc.sql("INSERT INTO agent_version_capabilities (agent_version_id, capability) VALUES (:v, :c)")
                                .param("v", id).param("c", c).update();
                    }
                    return id;
                });
        jdbc.sql("UPDATE agents SET current_version_id = :v, enabled = true WHERE id = :a")
                .param("v", v).param("a", agentId).update();
        catalog.invalidate();
    }

    /** A document row in the given status (ingestion is U10; tests only need the status). */
    public static UUID document(JdbcClient jdbc, UUID projectId, UUID userId, String status) {
        return jdbc.sql("""
                INSERT INTO documents (project_id, uploaded_by, filename, status) VALUES (:p, :u, 'paper.pdf', :s)
                RETURNING id
                """).param("p", projectId).param("u", userId).param("s", status).query(UUID.class).single();
    }

    /**
     * Adds a chunk to the document's current version, creating version 1 if needed (ingestion is U10).
     * Returns the chunk id.
     */
    public static UUID chunk(JdbcClient jdbc, UUID projectId, UUID documentId, int page, String content) {
        return chunk(jdbc, projectId, documentId, page, content, "TEXT");
    }

    /** As above, with a chunk type (TEXT, TABLE, ABSTRACT, CAPTION, REFERENCE). */
    public static UUID chunk(JdbcClient jdbc, UUID projectId, UUID documentId, int page, String content,
                             String chunkType) {
        UUID version = jdbc.sql("SELECT current_version_id FROM documents WHERE id = :d").param("d", documentId)
                .query((rs, i) -> rs.getObject(1, UUID.class)).optional().orElse(null);
        if (version == null) {
            version = jdbc.sql("""
                    INSERT INTO document_versions (project_id, document_id, version_no, object_key, sha256, size_bytes,
                        mime_type, page_count)
                    VALUES (:p, :d, 1, :key, repeat('b', 64), 1000, 'application/pdf', 10) RETURNING id
                    """).param("p", projectId).param("d", documentId).param("key", "test/" + documentId)
                    .query(UUID.class).single();
            jdbc.sql("UPDATE documents SET current_version_id = :v WHERE id = :d").param("v", version)
                    .param("d", documentId).update();
        }
        return jdbc.sql("""
                INSERT INTO document_chunks (project_id, document_version_id, ordinal, chunk_type, section_path,
                    page_start, page_end, content, token_count)
                VALUES (:p, :v, (SELECT coalesce(max(ordinal), 0) + 1 FROM document_chunks WHERE document_version_id = :v),
                    :type, 'Results', :page, :page, :content, 50)
                RETURNING id
                """).param("p", projectId).param("v", version).param("page", page).param("content", content)
                .param("type", chunkType)
                .query(UUID.class).single();
    }

    private static String read(String path) {
        try {
            // Tests run from backend/api; the exported contract schemas live at the repository root.
            return java.nio.file.Files.readString(java.nio.file.Path.of("../..", path), StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private TestAgents() {}
}
