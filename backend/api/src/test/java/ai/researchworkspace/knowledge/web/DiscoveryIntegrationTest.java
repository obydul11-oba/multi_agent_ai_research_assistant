package ai.researchworkspace.knowledge.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.execution.service.ExecutionMaintenance;
import ai.researchworkspace.testsupport.FakeRuntime;
import ai.researchworkspace.testsupport.ServiceTokens;
import ai.researchworkspace.testsupport.TestAgents;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import java.util.HashMap;
import java.util.LinkedHashMap;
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
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

/**
 * Research Discovery end to end on the Core side (blueprint Ch.12.3, Ch.24.4, Ch.24.5): a completed discovery run
 * writes its candidates as CANDIDATE sources with the runtime's verification; a DOI the project already holds is not
 * added again; a record matching an existing source by title, first author and year becomes a merge proposal.
 */
@IntegrationTest
class DiscoveryIntegrationTest {
    static final String RUNTIME = "Bearer " + ServiceTokens.agentRuntime();
    static final String AGENT = "test-discovery";
    static final JsonMapper JSON = new JsonMapper();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AgentCatalogService catalog;
    @Autowired ExecutionMaintenance maintenance;

    SignedIn owner;
    UUID projectId;
    UUID preprint;
    UUID conversationId;

    @BeforeEach
    void setUp() throws Exception {
        FakeRuntime.reset();
        TestAgents.agent(jdbc, catalog, AGENT, "Finds candidate papers.", List.of("literature.search"),
                List.of("FIND_SOURCES"), "[]", "research-discovery");
        owner = TestUsers.signUp(mvc, "discovery");
        MvcResult p = mvc.perform(owner.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Rice blast\",\"researchTopic\":\"rice blast detection\"}"))
                .andExpect(status().isCreated()).andReturn();
        projectId = UUID.fromString(JsonPath.read(body(p), "$.id"));
        MvcResult c = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/conversations"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + AGENT + "\",\"title\":\"Find papers\"}"))
                .andExpect(status().isCreated()).andReturn();
        conversationId = UUID.fromString(JsonPath.read(body(c), "$.id"));
        source("Already Here", "10.5555/present", "[\"X. Present\"]", 2020);
        preprint = source("Deep Rice Models", "10.48550/arxiv.2301.1", "[\"Lee, Min\"]", 2023);
    }

    @Test
    void candidatesBecomeCandidateSourcesWithVerificationAndMergeProposals() throws Exception {
        UUID run = start();
        String grant = claim(run);
        List<Map<String, Object>> candidates = List.of(
                candidate("Rice Blast Detection: a field study", "10.5555/A.1", List.of("Ada Fieldworker"), 2024),
                candidate("Already here", "10.5555/present", List.of("X. Present"), 2020),
                candidate("Deep rice models", "10.1000/journal.7", List.of("Min Lee"), 2024),
                candidate("A paper without a DOI", null, List.of("No Doi"), 2022),
                candidate("A retracted paper", "10.5555/retracted.9", List.of("R. Tracted"), 2021));
        Map<String, Object> output = Map.of("summary", "Five candidates found.", "claims", List.of(),
                "limitations", List.of(), "candidates", candidates, "excluded_count", 0,
                "search_log", List.of(Map.of("provider", "openalex", "query", "rice blast detection",
                        "searched_at", "2026-12-08T10:00:00Z", "result_count", 5)));
        List<Map<String, Object>> checks = List.of(
                check(0, "VERIFIED", "Crossref"), check(1, "VERIFIED", "Crossref"), check(2, "MISMATCH", "Crossref"),
                check(4, "RETRACTED", "Crossref"));
        internal(post("/internal/v1/executions/" + run + "/attempts/1/result").header("X-Execution-Grant", grant)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(Map.of(
                        "status", "COMPLETED", "output", output, "sourceChecks", checks))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));

        MvcResult list = mvc.perform(owner.apply(get(sources() + "?inclusion=CANDIDATE")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(4)).andReturn();
        List<Map<String, Object>> items = JsonPath.read(body(list), "$.items");
        Map<String, Map<String, Object>> byTitle = new HashMap<>();
        items.forEach(i -> byTitle.put((String) i.get("title"), i));

        assertThat(byTitle.get("Rice Blast Detection: a field study"))
                .containsEntry("doi", "10.5555/a.1").containsEntry("verificationStatus", "VERIFIED")
                .containsEntry("origin", "DISCOVERY").containsEntry("accessStatus", "OPEN")
                .containsEntry("relevanceReason", "Matches the topic.").containsEntry("year", 2024)
                .containsEntry("duplicateOfId", null);
        assertThat(byTitle.get("Deep rice models")).containsEntry("duplicateOfId", preprint.toString())
                .containsEntry("verificationStatus", "MISMATCH");
        assertThat(byTitle.get("A paper without a DOI")).containsEntry("verificationStatus", "UNVERIFIED")
                .containsEntry("doi", null);
        assertThat(byTitle.get("A retracted paper")).containsEntry("verificationStatus", "RETRACTED");
        assertThat(byTitle).doesNotContainKey("Already here");

        assertThat(jdbc.sql("""
                SELECT count(*) FROM project_sources WHERE project_id = :p AND discovered_by_execution_id = :e
                  AND verified_at IS NOT NULL AND external_ids ->> 'openalex' IS NOT NULL
                """).param("p", projectId).param("e", run).query(Integer.class).single()).isEqualTo(3);
        assertThat(jdbc.sql("""
                SELECT payload->>'sourceCount' FROM execution_events
                WHERE execution_id = :e AND payload->>'status' = 'COMPLETED'
                """).param("e", run).query(String.class).single()).isEqualTo("4");
        // The user includes a candidate (Ch.12.3).
        mvc.perform(owner.apply(patch(
                        sources() + "/" + byTitle.get("A retracted paper").get("sourceId")))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"inclusion\":\"EXCLUDED\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.inclusion").value("EXCLUDED"));
    }

    @Test
    void aResultWithABadSourceCheckIsRejected() throws Exception {
        UUID run = start();
        String grant = claim(run);
        internal(post("/internal/v1/executions/" + run + "/attempts/1/result").header("X-Execution-Grant", grant)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(Map.of(
                        "status", "COMPLETED", "output", Map.of(),
                        "sourceChecks", List.of(Map.of("candidateIndex", 0, "status", "PROBABLY"))))))
                .andExpect(status().isBadRequest());
    }

    String claim(UUID run) throws Exception {
        MvcResult r = internal(post("/internal/v1/executions/" + run + "/attempts")
                .contentType(MediaType.APPLICATION_JSON).content("{\"workerId\":\"discovery-test\"}"))
                .andExpect(status().isCreated()).andReturn();
        return JsonPath.read(body(r), "$.grantToken");
    }

    UUID start() throws Exception {
        MvcResult r = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/executions"))
                        .header("Idempotency-Key", "k-" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("agentId", AGENT, "conversationId", conversationId.toString(),
                                "input", Map.of("topic", "rice blast detection", "max_results", 5)))))
                .andExpect(status().isAccepted()).andReturn();
        maintenance.relayOnce();
        return UUID.fromString(JsonPath.read(body(r), "$.executionId"));
    }

    UUID source(String title, String doi, String authors, int year) {
        return jdbc.sql("""
                INSERT INTO project_sources (project_id, source_type, title, title_fingerprint, authors,
                  publication_year, doi, inclusion)
                VALUES (:p, 'PAPER', :t, lower(:t), cast(:a AS jsonb), :y, :d, 'INCLUDED') RETURNING id
                """).param("p", projectId).param("t", title).param("a", authors).param("y", year).param("d", doi)
                .query(UUID.class).single();
    }

    static Map<String, Object> candidate(String title, String doi, List<String> authors, int year) {
        Map<String, Object> c = new LinkedHashMap<>();
        c.put("provider", "openalex");
        c.put("provider_record_id", "W" + Math.abs(title.hashCode()));
        c.put("title", title);
        c.put("authors", authors);
        c.put("year", year);
        c.put("venue", "Journal of Tests");
        c.put("doi", doi);
        c.put("url", "https://example.org/" + Math.abs(title.hashCode()));
        c.put("abstract", "An abstract.");
        c.put("external_ids", Map.of("openalex", "W" + Math.abs(title.hashCode())));
        c.put("relevance_reason", "Matches the topic.");
        c.put("access_status", "OPEN");
        return c;
    }

    static Map<String, Object> check(int index, String status, String registry) {
        return Map.of("candidateIndex", index, "status", status, "registry", registry,
                "mismatches", List.of(), "checkedAt", "2026-12-08T10:00:01Z");
    }

    ResultActions internal(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", RUNTIME));
    }

    String sources() {
        return "/api/v1/projects/" + projectId + "/sources";
    }

    static String body(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString();
    }
}
