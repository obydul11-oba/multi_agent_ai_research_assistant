package ai.researchworkspace.data.web;

import static ai.researchworkspace.testsupport.TestDocuments.put;
import static ai.researchworkspace.testsupport.TestDocuments.sha;
import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.data.service.DataFileService;
import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.execution.service.ExecutionMaintenance;
import ai.researchworkspace.storage.repository.ObjectStore;
import ai.researchworkspace.testsupport.FakeRuntime;
import ai.researchworkspace.testsupport.ServiceTokens;
import ai.researchworkspace.testsupport.TestAgents;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

/**
 * Data files through HTTP against real PostgreSQL and SeaweedFS (FR-18, D86): register, PUT, complete and profile,
 * rejection, duplicates, delete, sweep, the DATA_FILE prerequisite, the start check and the execution-scoped read.
 */
@IntegrationTest
class DataFileIntegrationTest {
    static final JsonMapper JSON = new JsonMapper();
    static final String RUNTIME = "Bearer " + ServiceTokens.agentRuntime();
    static final String GRANT = "X-Execution-Grant";
    static final String STATS = "test-stats";
    static final byte[] TRIAL = """
            plot,variety,yield_t_ha,treated
            1,A,4.1,true
            2,A,4.5,false
            3,B,5.2,true
            4,B,NA,false
            """.getBytes(StandardCharsets.UTF_8);

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AgentCatalogService catalog;
    @Autowired ExecutionMaintenance maintenance;
    @Autowired DataFileService service;
    @Autowired ObjectStore store;

    SignedIn owner;
    UUID projectId;

    @BeforeEach
    void setUp() throws Exception {
        FakeRuntime.reset();
        TestAgents.seed(jdbc, catalog);
        TestAgents.agent(jdbc, catalog, STATS, "Statistics", List.of("statistics.analyze"), List.of("RESULT"),
                "[{\"type\":\"DATA_FILE\",\"minimum\":1,\"severity\":\"RECOMMENDED\"}]", "statistical-analysis");
        owner = TestUsers.signUp(mvc, "data");
        MvcResult p = mvc.perform(owner.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                .content("{\"name\":\"Trial data\",\"researchTopic\":\"rice yield\"}")).andExpect(status().isCreated())
                .andReturn();
        projectId = UUID.fromString(JsonPath.read(body(p), "$.id"));
    }

    @Test
    void uploadProfileListReadByARunAndDelete() throws Exception {
        MvcResult reg = register("trial plots.csv", TRIAL, "text/csv").andExpect(status().isCreated())
                .andExpect(jsonPath("$.dataFile.status").value("PENDING"))
                .andExpect(jsonPath("$.upload.method").value("PUT")).andReturn();
        UUID id = UUID.fromString(JsonPath.read(body(reg), "$.dataFile.dataFileId"));
        String url = JsonPath.read(body(reg), "$.upload.url");
        assertThat(url).contains("/projects/" + projectId + "/data/" + id + ".csv").doesNotContain("trial");

        complete(id).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("UPLOAD_MISSING"));
        assertThat(put(url, TRIAL, "text/csv")).isEqualTo(200);
        complete(id).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("READY"))
                .andExpect(jsonPath("$.rowCount").value(4))
                .andExpect(jsonPath("$.columns.length()").value(4))
                .andExpect(jsonPath("$.columns[0].type").value("INTEGER"))
                .andExpect(jsonPath("$.columns[2].name").value("yield_t_ha"))
                .andExpect(jsonPath("$.columns[2].type").value("NUMBER"))
                .andExpect(jsonPath("$.columns[2].missing").value(1))
                .andExpect(jsonPath("$.columns[3].type").value("BOOLEAN"));
        complete(id).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("READY"));   // repeatable
        mvc.perform(owner.apply(get(base()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].dataFileId").value(id.toString()))
                .andExpect(jsonPath("$.items[0].filename").value("trial plots.csv"));
        assertThat(service.readyCount(projectId)).isEqualTo(1);

        // The same content again is a duplicate.
        register("copy.csv", TRIAL, "text/csv").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DUPLICATE_DATA_FILE"));

        // A run that names the file reads its profile and text; another file is refused.
        UUID conversation = conversation();
        UUID run = start(conversation, Map.of("question", "Does variety B yield more than A?",
                "design", "Field trial, two varieties", "data_file_id", id.toString(),
                "variables", List.of(Map.of("name", "yield_t_ha", "type", "CONTINUOUS", "role", "OUTCOME"),
                        Map.of("name", "variety", "type", "NOMINAL", "role", "GROUPING"))))
                .andExpect(status().isAccepted()).andReturn().getResponse().getContentAsString()
                .transform(s -> UUID.fromString(JsonPath.read(s, "$.executionId")));
        maintenance.relayOnce();
        String grant = JsonPath.read(body(internal(post("/internal/v1/executions/" + run + "/attempts")
                .contentType(MediaType.APPLICATION_JSON).content("{\"workerId\":\"data-test\"}"))
                .andExpect(status().isCreated()).andReturn()), "$.grantToken");
        String path = "/internal/v1/executions/" + run + "/data-files/";
        internal(get(path + id).header(GRANT, grant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.rowCount").value(4))
                .andExpect(jsonPath("$.delimiter").value(","))
                .andExpect(jsonPath("$.columns[1].name").value("variety"))
                .andExpect(jsonPath("$.text").value(new String(TRIAL, StandardCharsets.UTF_8)));
        internal(get(path + UUID.randomUUID()).header(GRANT, grant)).andExpect(status().isForbidden());
        internal(get(path + id)).andExpect(status().isForbidden());

        // Not deletable while the run is unfinished; afterwards the row and the object go.
        mvc.perform(owner.apply(delete(base() + "/" + id))).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("DATA_FILE_IN_USE"));
        mvc.perform(owner.apply(post("/api/v1/executions/" + run + "/cancel"))).andExpect(status().isAccepted());
        jdbc.sql("UPDATE agent_executions SET status = 'CANCELLED' WHERE id = :e").param("e", run).update();
        mvc.perform(owner.apply(delete(base() + "/" + id))).andExpect(status().isNoContent());
        mvc.perform(owner.apply(get(base() + "/" + id))).andExpect(status().isNotFound());
        assertThat(store.read("projects/" + projectId + "/data/" + id + ".csv", 100)).isEmpty();
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'data_file.delete' AND target_id = :t")
                .param("t", id.toString()).query(Integer.class).single()).isEqualTo(1);
    }

    @Test
    void registrationAndContentAreChecked() throws Exception {
        register("table.xlsx", TRIAL, "text/csv").andExpect(status().isUnsupportedMediaType());
        register("table.csv", TRIAL, "application/pdf").andExpect(status().isUnsupportedMediaType());
        mvc.perform(owner.apply(post(base())).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("filename", "big.csv", "sizeBytes", 11L * 1024 * 1024,
                        "mimeType", "text/csv", "sha256", "a".repeat(64)))))
                .andExpect(status().isPayloadTooLarge());

        // Bytes that are not a usable CSV: FAILED with the reason; the object is removed.
        byte[] ragged = "a,b\n1,2,3\n".getBytes(StandardCharsets.UTF_8);
        MvcResult reg = register("ragged.csv", ragged, "text/csv").andExpect(status().isCreated()).andReturn();
        UUID id = UUID.fromString(JsonPath.read(body(reg), "$.dataFile.dataFileId"));
        assertThat(put(JsonPath.read(body(reg), "$.upload.url"), ragged, "text/csv")).isEqualTo(200);
        complete(id).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("FILE_REJECTED"))
                .andExpect(jsonPath("$.reason").value("Row 2 has 3 values; the header has 2"));
        mvc.perform(owner.apply(get(base() + "/" + id))).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.failureReason").value("Row 2 has 3 values; the header has 2"));
        assertThat(store.read("projects/" + projectId + "/data/" + id + ".csv", 100)).isEmpty();
        // A failed file does not block a corrected upload of the same bytes later.
        register("ragged.csv", ragged, "text/csv").andExpect(status().isCreated());

        // A viewer cannot upload.
        SignedIn viewer = TestUsers.signUp(mvc, "viewer");
        jdbc.sql("INSERT INTO project_members (project_id, user_id, role) VALUES (:p, :u, 'VIEWER')")
                .param("p", projectId).param("u", viewer.id()).update();
        mvc.perform(viewer.apply(get(base()))).andExpect(status().isOk());
        mvc.perform(viewer.apply(post(base())).contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(
                        Map.of("filename", "v.csv", "sizeBytes", 4, "mimeType", "text/csv", "sha256", "b".repeat(64)))))
                .andExpect(status().isForbidden());
    }

    @Test
    void aRunNeedsAReadyFileOfTheProjectAndTheFactCounts() throws Exception {
        UUID conversation = conversation();
        Map<String, Object> input = Map.of("question", "Does variety B yield more than A?", "design", "Trial",
                "variables", List.of(Map.of("name", "yield", "type", "CONTINUOUS", "role", "OUTCOME")),
                "data_file_id", UUID.randomUUID().toString());
        start(conversation, input).andExpect(status().isBadRequest());
        MvcResult reg = register("pending.csv", TRIAL, "text/csv").andReturn();
        String pending = JsonPath.read(body(reg), "$.dataFile.dataFileId");
        start(conversation, Map.of("question", "Does variety B yield more than A?", "design", "Trial",
                "variables", input.get("variables"), "data_file_id", pending))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("DATA_FILE_NOT_READY"));
        assertThat(service.readyCount(projectId)).isZero();

        // The sweeper removes pending files whose retention passed.
        jdbc.sql("UPDATE data_files SET expires_at = now() - interval '1 minute' WHERE id = cast(:d AS uuid)")
                .param("d", pending).update();
        assertThat(service.sweepOnce()).isGreaterThanOrEqualTo(1);
        mvc.perform(owner.apply(get(base() + "/" + pending))).andExpect(status().isNotFound());
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    String base() {
        return "/api/v1/projects/" + projectId + "/data-files";
    }

    ResultActions register(String filename, byte[] bytes, String mime) throws Exception {
        return mvc.perform(owner.apply(post(base())).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("filename", filename, "sizeBytes", bytes.length,
                        "mimeType", mime, "sha256", sha(bytes)))));
    }

    ResultActions complete(UUID id) throws Exception {
        return mvc.perform(owner.apply(post(base() + "/" + id + "/complete")));
    }

    UUID conversation() throws Exception {
        MvcResult c = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/conversations"))
                .contentType(MediaType.APPLICATION_JSON).content("{\"agentId\":\"" + STATS + "\",\"title\":\"Yield\"}"))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(JsonPath.read(body(c), "$.id"));
    }

    ResultActions start(UUID conversation, Map<String, Object> input) throws Exception {
        return mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/executions"))
                .header("Idempotency-Key", "k-" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("agentId", STATS, "conversationId", conversation.toString(),
                        "input", input))));
    }

    ResultActions internal(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder req)
            throws Exception {
        return mvc.perform(req.header("Authorization", RUNTIME));
    }

    static String body(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString();
    }
}
