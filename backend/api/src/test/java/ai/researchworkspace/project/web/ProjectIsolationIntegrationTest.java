package ai.researchworkspace.project.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

/**
 * Two-user isolation over every route that takes an id (blueprint NFR-08, Ch.25.2 "automated two-tenant suite over
 * every route"; Ch.29.2 question 7). {@link #everyRouteWithAnIdIsInTheIsolationTable} fails when a new route is added
 * without being added to {@link #ROUTES}, so the suite cannot silently fall behind.
 */
@IntegrationTest
class ProjectIsolationIntegrationTest {

    /** Method, path template, JSON body (null for none). Placeholders: {projectId}, {noteId}. */
    record Route(HttpMethod method, String path, String body) {
        String key() { return method + " " + path; }
    }

    static final List<Route> ROUTES = List.of(
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}", null),
            new Route(HttpMethod.PATCH, "/api/v1/projects/{projectId}", "{\"name\":\"stolen\"}"),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/archive", null),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/unarchive", null),
            new Route(HttpMethod.DELETE, "/api/v1/projects/{projectId}", "{\"confirmName\":\"Victim project\"}"),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/notes", "{\"title\":\"x\",\"body\":\"y\"}"),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/notes", null),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/notes/{noteId}", null),
            new Route(HttpMethod.PATCH, "/api/v1/projects/{projectId}/notes/{noteId}", "{\"title\":\"stolen\"}"),
            new Route(HttpMethod.DELETE, "/api/v1/projects/{projectId}/notes/{noteId}", null),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/conversations",
                    "{\"agentId\":\"test-review\",\"title\":\"x\"}"),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/conversations", null),
            new Route(HttpMethod.GET, "/api/v1/conversations/{conversationId}", null),
            new Route(HttpMethod.GET, "/api/v1/conversations/{conversationId}/messages", null),
            new Route(HttpMethod.POST, "/api/v1/conversations/{conversationId}/messages", "{\"content\":\"x\"}"),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/executions",
                    "{\"agentId\":\"test-review\",\"conversationId\":\"{conversationId}\",\"input\":{}}"),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/executions", null),
            new Route(HttpMethod.GET, "/api/v1/executions/{executionId}", null),
            new Route(HttpMethod.GET, "/api/v1/executions/{executionId}/events", null),
            new Route(HttpMethod.GET, "/api/v1/executions/{executionId}/timeline", null),
            new Route(HttpMethod.POST, "/api/v1/executions/{executionId}/cancel", null),
            new Route(HttpMethod.POST, "/api/v1/executions/{executionId}/answer", "{\"answer\":\"x\"}"),
            new Route(HttpMethod.POST, "/api/v1/executions/{executionId}/resume", null),
            new Route(HttpMethod.POST, "/api/v1/executions/{executionId}/output/reuse", "{\"decision\":\"APPROVE\"}"),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/recommendations",
                    "{\"requestText\":\"Compare the canary papers please\"}"),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/recommendations/{requestId}", null),
            new Route(HttpMethod.POST,
                    "/api/v1/projects/{projectId}/recommendations/{requestId}/items/{recommendationId}/dismiss", null),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/documents", "{\"filename\":\"x.pdf\","
                    + "\"sizeBytes\":10,\"mimeType\":\"application/pdf\",\"sha256\":\"" + "a".repeat(64) + "\"}"),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/documents", null),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/documents/{documentId}/versions",
                    "{\"filename\":\"x.pdf\",\"sizeBytes\":10,\"mimeType\":\"application/pdf\",\"sha256\":\""
                            + "b".repeat(64) + "\"}"),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/documents/{documentId}/complete", null),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/documents/{documentId}/status", null),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/documents/{documentId}/content", null),
            new Route(HttpMethod.DELETE, "/api/v1/projects/{projectId}/documents/{documentId}", null),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/data-files", "{\"filename\":\"x.csv\","
                    + "\"sizeBytes\":10,\"mimeType\":\"text/csv\",\"sha256\":\"" + "c".repeat(64) + "\"}"),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/data-files", null),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/data-files/{dataFileId}", null),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/data-files/{dataFileId}/complete", null),
            new Route(HttpMethod.DELETE, "/api/v1/projects/{projectId}/data-files/{dataFileId}", null),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/findings", null),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/findings/{findingId}", null),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/findings/{findingId}/approve",
                    "{\"version\":0}"),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/findings/{findingId}/reject",
                    "{\"version\":0}"),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/findings/{findingId}/revise",
                    "{\"version\":0,\"statement\":\"stolen statement\"}"),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/findings/bulk-approve",
                    "{\"items\":[{\"findingId\":\"{findingId}\",\"version\":0}]}"),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/sources", null),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/sources/{sourceId}", null),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/sources/{sourceId}/merge",
                    "{\"decision\":\"CONFIRM\"}"),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/chunks/{chunkId}", null),
            new Route(HttpMethod.PATCH, "/api/v1/projects/{projectId}/sources/{sourceId}",
                    "{\"inclusion\":\"EXCLUDED\"}"),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/knowledge/search",
                    "{\"query\":\"canary-7f3a\"}"),
            new Route(HttpMethod.GET, "/api/v1/projects/{projectId}/handoffs", null),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/handoffs/{handoffId}/accept",
                    "{\"conversationId\":\"{conversationId}\"}"),
            new Route(HttpMethod.POST, "/api/v1/projects/{projectId}/handoffs/{handoffId}/decline", null));

    /**
     * Id-bearing routes that are not tenant data, so the two-user check does not apply. Each needs a reason.
     * Agents are a global, read-only catalog for every signed-in user (Ch.20.5); disabled agents are 404 for all.
     */
    static final Set<String> GLOBAL_ROUTES = Set.of(
            "GET /api/v1/agents/{agentId}",
            "GET /api/v1/agents/{agentId}/capabilities");

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mappings;

    SignedIn owner;
    SignedIn outsider;
    String projectId;
    String noteId;
    String conversationId;
    String executionId;
    String requestId;
    String recommendationId;
    String documentId;
    String findingId;
    String sourceId;
    String handoffId;
    String chunkId;
    String dataFileId;
    @Autowired ai.researchworkspace.agent.service.AgentCatalogService catalog;

    @BeforeEach
    void setUp() throws Exception {
        owner = TestUsers.signUp(mvc, "owner");
        outsider = TestUsers.signUp(mvc, "outsider");
        projectId = create(owner, "Victim project");
        MvcResult note = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/notes"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Secret\",\"body\":\"canary-7f3a\"}"))
                .andExpect(status().isCreated()).andReturn();
        noteId = JsonPath.read(note.getResponse().getContentAsString(), "$.noteId");
        // A conversation and an execution in the victim project.
        ai.researchworkspace.testsupport.TestAgents.seed(jdbc, catalog);
        UUID doc = ai.researchworkspace.testsupport.TestAgents.document(jdbc, UUID.fromString(projectId), owner.id(),
                "READY");
        documentId = doc.toString();
        chunkId = ai.researchworkspace.testsupport.TestAgents.chunk(jdbc, UUID.fromString(projectId), doc, 1,
                "canary-7f3a passage").toString();
        MvcResult conv = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/conversations"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"agentId\":\"test-review\",\"title\":\"Secret thread\"}"))
                .andExpect(status().isCreated()).andReturn();
        conversationId = JsonPath.read(conv.getResponse().getContentAsString(), "$.id");
        MvcResult exec = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/executions"))
                        .header("Idempotency-Key", "isolation-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"test-review\",\"conversationId\":\"" + conversationId
                                + "\",\"input\":{\"question\":\"canary-7f3a question\",\"document_ids\":[\"" + doc + "\"]}}"))
                .andExpect(status().isAccepted()).andReturn();
        executionId = JsonPath.read(exec.getResponse().getContentAsString(), "$.executionId");
        // A stored recommendation request with one item (Ch.20.6).
        requestId = UUID.randomUUID().toString();
        jdbc.sql("""
                INSERT INTO recommendation_requests (id, project_id, user_id, request_text, intent, analyzer_mode,
                    scoring_version)
                VALUES (cast(:r AS uuid), cast(:p AS uuid), :u, 'canary-7f3a request', '{}', 'LLM', 'score-v1')
                """).param("r", requestId).param("p", projectId).param("u", owner.id()).update();
        recommendationId = jdbc.sql("""
                INSERT INTO recommendations (project_id, request_id, agent_id, agent_version_id, rank, score,
                    match_band, score_components, reason)
                SELECT cast(:p AS uuid), cast(:r AS uuid), a.id, a.current_version_id, 1, 0.9, 'STRONG', '{}', 'canary'
                FROM agents a WHERE a.id = 'test-review'
                RETURNING id::text
                """).param("p", projectId).param("r", requestId).query(String.class).single();
        // A proposed finding and a source (Ch.20.11).
        findingId = jdbc.sql("""
                INSERT INTO research_findings (project_id, created_by_user_id, finding_type, category, statement)
                VALUES (cast(:p AS uuid), :u, 'SUPPORTED', 'RESULT', 'canary-7f3a finding') RETURNING id::text
                """).param("p", projectId).param("u", owner.id()).query(String.class).single();
        sourceId = jdbc.sql("""
                INSERT INTO project_sources (project_id, source_type, title, title_fingerprint)
                VALUES (cast(:p AS uuid), 'PAPER', 'canary-7f3a source', 'canary') RETURNING id::text
                """).param("p", projectId).query(String.class).single();
        // A READY data file (FR-18).
        dataFileId = jdbc.sql("""
                INSERT INTO data_files (project_id, uploaded_by, filename, object_key, size_bytes, sha256, status,
                    row_count, delimiter, columns, expires_at)
                VALUES (cast(:p AS uuid), :u, 'canary.csv', 'projects/' || :p || '/data/canary.csv', 10, :h, 'READY',
                    1, ',', '[]', now() + interval '1 day') RETURNING id::text
                """).param("p", projectId).param("u", owner.id()).param("h", "d".repeat(64))
                .query(String.class).single();
        // A handoff proposed by the execution (Ch.20.8).
        handoffId = jdbc.sql("""
                INSERT INTO handoff_requests (project_id, source_execution_id, needed_capability, reason,
                    proposed_input)
                VALUES (cast(:p AS uuid), cast(:e AS uuid), 'paper.search', 'canary-7f3a reason', '{}')
                RETURNING id::text
                """).param("p", projectId).param("e", executionId).query(String.class).single();
    }

    String create(SignedIn user, String name) throws Exception {
        MvcResult r = mvc.perform(user.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"researchTopic\":\"rice\"}"))
                .andExpect(status().isCreated()).andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.id");
    }

    String fill(String template) {
        return template.replace("{projectId}", projectId).replace("{noteId}", noteId)
                .replace("{conversationId}", conversationId).replace("{executionId}", executionId)
                .replace("{requestId}", requestId).replace("{recommendationId}", recommendationId)
                .replace("{documentId}", documentId).replace("{findingId}", findingId)
                .replace("{sourceId}", sourceId).replace("{handoffId}", handoffId)
                .replace("{chunkId}", chunkId).replace("{dataFileId}", dataFileId);
    }

    void cancelSetUpExecution() throws Exception {
        mvc.perform(owner.apply(post("/api/v1/executions/" + executionId + "/cancel")))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    @Test
    void everyRouteWithAnIdIsInTheIsolationTable() {
        Set<String> registered = new TreeSet<>();
        mappings.getHandlerMethods().forEach((info, handler) -> {
            if (info.getPathPatternsCondition() == null) {
                return;
            }
            for (String pattern : info.getPathPatternsCondition().getPatternValues()) {
                if (pattern.startsWith("/api/") && pattern.contains("{")) {
                    info.getMethodsCondition().getMethods().forEach(m -> registered.add(m.name() + " " + pattern));
                }
            }
        });
        Set<String> covered = new TreeSet<>(GLOBAL_ROUTES);
        ROUTES.forEach(r -> covered.add(r.key()));
        assertThat(covered).as("add every new id-bearing route to ROUTES (or, with a reason, GLOBAL_ROUTES)")
                .isEqualTo(registered);
    }

    @Test
    void outsiderGets404OnEveryRouteAndChangesNothing() throws Exception {
        for (Route route : ROUTES) {
            var req = outsider.apply(request(route.method(), fill(route.path())))
                    .header("Idempotency-Key", "outsider-" + UUID.randomUUID());
            if (route.body() != null) {
                req = req.contentType(MediaType.APPLICATION_JSON).content(fill(route.body()));
            }
            mvc.perform(req)
                    .andExpect(status().isNotFound())
                    .andExpect(jsonPath("$.code").value("NOT_FOUND"));
        }
        // Nothing changed for the owner.
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.name").value("Victim project"))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.version").value(0));
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/notes/" + noteId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.title").value("Secret"));
        mvc.perform(owner.apply(get("/api/v1/executions/" + executionId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CREATED"))
                .andExpect(jsonPath("$.cancelRequested").value(false));
        mvc.perform(owner.apply(get("/api/v1/conversations/" + conversationId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.messageCount").value(0));
        assertThat(jdbc.sql("SELECT count(*) FROM agent_executions WHERE project_id = :p")
                .param("p", UUID.fromString(projectId)).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM recommendation_requests WHERE project_id = :p")
                .param("p", UUID.fromString(projectId)).query(Long.class).single()).isEqualTo(1);
        assertThat(jdbc.sql("SELECT user_decision FROM recommendations WHERE id = cast(:i AS uuid)")
                .param("i", recommendationId).query(String.class).single()).isEqualTo("PENDING");
        assertThat(jdbc.sql("SELECT status || count(*) OVER () FROM documents WHERE project_id = :p")
                .param("p", UUID.fromString(projectId)).query(String.class).single()).isEqualTo("READY1");
        assertThat(jdbc.sql("SELECT review_status || version FROM research_findings WHERE id = cast(:i AS uuid)")
                .param("i", findingId).query(String.class).single()).isEqualTo("PROPOSED0");
        assertThat(jdbc.sql("SELECT inclusion FROM project_sources WHERE id = cast(:i AS uuid)")
                .param("i", sourceId).query(String.class).single()).isEqualTo("CANDIDATE");
        assertThat(jdbc.sql("SELECT status FROM handoff_requests WHERE id = cast(:i AS uuid)")
                .param("i", handoffId).query(String.class).single()).isEqualTo("PROPOSED");
        // The outsider's list does not contain it, and the canary appears nowhere in their responses.
        String list = mvc.perform(outsider.apply(get("/api/v1/projects"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(list).doesNotContain(projectId).doesNotContain("canary-7f3a");
        // Denials were audited.
        assertThat(jdbc.sql("""
                SELECT count(*) FROM audit_log WHERE actor_id = :u AND action = 'project.access' AND outcome = 'DENIED'
                """).param("u", outsider.id().toString()).query(Long.class).single()).isEqualTo(ROUTES.size());
    }

    @Test
    void oneProjectsNoteCannotBeReachedThroughAnotherProject() throws Exception {
        String otherProject = create(outsider, "Outsider project");
        mvc.perform(outsider.apply(get("/api/v1/projects/" + otherProject + "/notes/" + noteId)))
                .andExpect(status().isNotFound());
        mvc.perform(outsider.apply(patch("/api/v1/projects/" + otherProject + "/notes/" + noteId))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"stolen\"}"))
                .andExpect(status().isNotFound());
    }

    @Test
    void roleMatrixAndArchivedReadOnly() throws Exception {
        cancelSetUpExecution();   // archive and delete are refused while an execution is unfinished (U03)
        SignedIn viewer = TestUsers.signUp(mvc, "viewer");
        SignedIn editor = TestUsers.signUp(mvc, "editor");
        addMember(viewer, "VIEWER");
        addMember(editor, "EDITOR");
        String notes = "/api/v1/projects/" + projectId + "/notes";
        String note = "{\"title\":\"t\",\"body\":\"b\"}";

        mvc.perform(viewer.apply(get("/api/v1/projects/" + projectId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.role").value("VIEWER"));
        mvc.perform(viewer.apply(post(notes)).contentType(MediaType.APPLICATION_JSON).content(note))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE"));
        mvc.perform(editor.apply(post(notes)).contentType(MediaType.APPLICATION_JSON).content(note))
                .andExpect(status().isCreated());
        mvc.perform(editor.apply(patch("/api/v1/projects/" + projectId)).header("If-Match", "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"researchTopic\":\"field images\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.version").value(1));
        mvc.perform(editor.apply(post("/api/v1/projects/" + projectId + "/archive")))
                .andExpect(status().isForbidden());

        mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/archive")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ARCHIVED"));
        mvc.perform(editor.apply(post(notes)).contentType(MediaType.APPLICATION_JSON).content(note))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PROJECT_ARCHIVED"));
        mvc.perform(viewer.apply(get(notes))).andExpect(status().isOk());
        mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/unarchive")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
    }

    @Test
    void lifecycleVersioningPaginationAndDeletion() throws Exception {
        cancelSetUpExecution();   // archive and delete are refused while an execution is unfinished (U03)
        for (int i = 0; i < 3; i++) {
            create(owner, "Extra " + i);
        }
        MvcResult first = mvc.perform(owner.apply(get("/api/v1/projects?limit=2")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2)).andReturn();
        String cursor = JsonPath.read(first.getResponse().getContentAsString(), "$.nextCursor");
        mvc.perform(owner.apply(get("/api/v1/projects?limit=2&cursor=" + cursor)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(2))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());

        mvc.perform(owner.apply(patch("/api/v1/projects/" + projectId)).header("If-Match", "\"5\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isPreconditionFailed());

        mvc.perform(owner.apply(request(HttpMethod.DELETE, "/api/v1/projects/" + projectId))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"confirmName\":\"victim project\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("CONFIRMATION_MISMATCH"));
        mvc.perform(owner.apply(request(HttpMethod.DELETE, "/api/v1/projects/" + projectId))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"confirmName\":\"Victim project\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("PENDING_DELETION"));
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId))).andExpect(status().isNotFound());
        String list = mvc.perform(owner.apply(get("/api/v1/projects?limit=100"))).andReturn().getResponse()
                .getContentAsString();
        assertThat(list).doesNotContain(projectId);
    }

    private void addMember(SignedIn user, String role) {
        jdbc.sql("INSERT INTO project_members (project_id, user_id, role) VALUES (:p, :u, :r)")
                .param("p", UUID.fromString(projectId)).param("u", user.id()).param("r", role).update();
    }
}
