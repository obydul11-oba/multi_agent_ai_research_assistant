package ai.researchworkspace.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.repository.AuditRepository;
import ai.researchworkspace.common.service.AuditService;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import java.util.stream.IntStream;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.core.io.ClassPathResource;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.jdbc.Sql;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

/** U01 acceptance: Flyway schema (Appendix B), isolation test (p.152), hybrid search (Ch.15.9), audit, health. */
@IntegrationTest
@Transactional
class SchemaIntegrationTest {
    static final UUID P1 = UUID.fromString("10000000-0000-0000-0000-000000000001");
    static final UUID P2 = UUID.fromString("10000000-0000-0000-0000-000000000002");
    static final String EMBEDDING = IntStream.range(0, 1024).mapToObj(i -> "0.1")
            .collect(Collectors.joining(",", "[", "]"));

    @Autowired JdbcClient jdbc;
    @Autowired AuditService audit;
    @Autowired AuditRepository auditRepository;
    @Autowired MockMvc mvc;

    @Test
    void flywayCreatesTheBlueprintTablesPlusAdditionsOnPostgres18WithExtensions() {
        List<String> tables = jdbc.sql("""
                SELECT table_name FROM information_schema.tables
                WHERE table_schema = 'public' AND table_type = 'BASE TABLE'
                  AND table_name <> 'flyway_schema_history' ORDER BY table_name
                """).query(String.class).list();
        // The blueprint's 30 tables (Ch.17) plus additions recorded as deviations: document_uploads (V4, D31) and
        // data_files (V8, D86: the CSV tables Ch.31.9 plans), auth_tokens (V9, D97: Ch.25.1 email links).
        assertThat(tables).hasSize(33).contains("document_uploads", "data_files", "auth_tokens",
                "users", "projects", "agent_executions", "execution_attempts", "document_chunks",
                "chunk_embeddings", "research_findings", "finding_evidence", "outbox_events", "audit_log");
        assertThat(jdbc.sql("SELECT extname FROM pg_extension").query(String.class).list())
                .contains("vector", "citext");
        int major = jdbc.sql("SELECT current_setting('server_version_num')::int / 10000").query(Integer.class).single();
        assertThat(major).isGreaterThanOrEqualTo(18);
        assertThat(jdbc.sql("SELECT count(*) FROM pg_indexes WHERE indexname = 'ix_emb_hnsw'")
                .query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    @Sql("/db/isolation-seed.sql")
    void crossProjectEvidenceIsRejectedByCompositeForeignKey() {
        // Appendix B isolation test: evidence in project 2 may not cite a chunk of project 1.
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO finding_evidence(project_id, finding_id, chunk_id, relation, quote, quote_sha256, quote_located)
                VALUES (:p2, '50000000-0000-0000-0000-000000000002', '40000000-0000-0000-0000-000000000001',
                        'SUPPORTS', 'q', repeat('a', 64), true)
                """).param("p2", P2).update())
                .isInstanceOf(DataIntegrityViolationException.class)
                .rootCause().isInstanceOf(SQLException.class)
                .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("23503"));
    }

    @Test
    @Sql("/db/isolation-seed.sql")
    void hybridSearchFindsProjectOneChunkAndNothingForProjectTwo() throws Exception {
        String sql = new ClassPathResource("db/hybrid_search.sql").getContentAsString(StandardCharsets.UTF_8);
        List<Map<String, Object>> p1 = search(sql, P1);
        assertThat(p1).hasSize(1);
        assertThat(p1.getFirst().get("chunk_id").toString()).isEqualTo("40000000-0000-0000-0000-000000000001");
        assertThat(p1.getFirst().get("page_start")).isEqualTo(1);
        assertThat(search(sql, P2)).isEmpty();
    }

    @Test
    void runtimeRoleOwnsOnlyTheCheckpointSchema() {
        // V3: the Python runtime's role (Ch.7.3 rule 4) exists, owns agent_rt, and cannot read business tables.
        assertThat(jdbc.sql("SELECT nspowner::regrole::text FROM pg_namespace WHERE nspname = 'agent_rt'")
                .query(String.class).single()).isEqualTo("rw_runtime");
        assertThat(jdbc.sql("SELECT has_table_privilege('rw_runtime', 'public.users', 'SELECT')")
                .query(Boolean.class).single()).isFalse();
        assertThat(jdbc.sql("SELECT has_table_privilege('rw_runtime', 'public.agent_executions', 'INSERT')")
                .query(Boolean.class).single()).isFalse();
        assertThat(jdbc.sql("SELECT rolsuper OR rolcreaterole OR rolcreatedb FROM pg_roles WHERE rolname = 'rw_runtime'")
                .query(Boolean.class).single()).isFalse();
        jdbc.sql("SET LOCAL ROLE rw_runtime").update();
        assertThatThrownBy(() -> jdbc.sql("SELECT count(*) FROM public.users").query(Long.class).single())
                .rootCause().isInstanceOf(SQLException.class)
                .satisfies(e -> assertThat(((SQLException) e).getSQLState()).isEqualTo("42501"));
    }

    @Test
    void emailUniquenessIsCaseInsensitive() {
        // users.email is citext UNIQUE, so two spellings of one address cannot both register.
        assertThatThrownBy(() -> jdbc.sql("""
                INSERT INTO users(email, password_hash, display_name)
                VALUES ('X@Example.org', 'h', 'x'), ('x@example.org', 'h', 'y')
                """).update()).isInstanceOf(DataIntegrityViolationException.class);
    }

    @Test
    void auditRowsAreWritten() {
        UUID project = UUID.randomUUID();
        long id = audit.record(new AuditEvent(ActorType.SYSTEM, "test", project, "project.create",
                "project", project.toString(), Outcome.ALLOWED, Map.of("k", 1), "trace-1"));
        assertThat(id).isPositive();
        assertThat(auditRepository.recentActions(project, 5)).containsExactly("project.create");
        assertThat(jdbc.sql("SELECT detail->>'k' FROM audit_log WHERE id = :id").param("id", id)
                .query(String.class).single()).isEqualTo("1");
    }

    @Test
    void healthIsUp() throws Exception {
        mvc.perform(get("/actuator/health")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
    }

    @Test
    void unknownApiRouteUsesProblemFormat() throws Exception {
        // Deny by default: an anonymous caller learns nothing about which routes exist.
        mvc.perform(get("/api/v1/does-not-exist"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.type").value("urn:rw:error:UNAUTHENTICATED"));
        // A signed-in caller gets a 404 problem.
        var user = ai.researchworkspace.testsupport.TestUsers.signUp(mvc, "schema");
        mvc.perform(user.apply(get("/api/v1/does-not-exist")))
                .andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("NOT_FOUND"))
                .andExpect(jsonPath("$.type").value("urn:rw:error:NOT_FOUND"));
    }

    private List<Map<String, Object>> search(String sql, UUID project) {
        return jdbc.sql(sql).param("project", project).param("query", "crop disease")
                .param("embedding", EMBEDDING).param("model", "m").param("limit", 5)
                .query().listOfRows();
    }
}
