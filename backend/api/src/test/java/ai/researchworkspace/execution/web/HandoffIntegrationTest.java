package ai.researchworkspace.execution.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.execution.service.ExecutionMaintenance;
import ai.researchworkspace.execution.service.HandoffService;
import ai.researchworkspace.testsupport.FakeRuntime;
import ai.researchworkspace.testsupport.ServiceTokens;
import ai.researchworkspace.testsupport.TestAgents;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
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
 * Handoffs (blueprint Ch.14.3, Ch.20.8, Workflow E of Ch.27.5): a completed run's proposals are mapped to an enabled
 * agent with only valid input kept; nothing runs until a user accepts through the normal start path; closed and
 * expired proposals answer 409 HANDOFF_CLOSED; a quota refusal leaves the proposal open.
 */
@IntegrationTest
class HandoffIntegrationTest {
    static final String RUNTIME = "Bearer " + ServiceTokens.agentRuntime();
    static final String GAP = "test-gap";
    static final String FINDER = "test-finder";
    static final JsonMapper JSON = new JsonMapper();

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AgentCatalogService catalog;
    @Autowired ExecutionMaintenance maintenance;
    @Autowired HandoffService handoffService;

    SignedIn owner;
    UUID projectId;
    List<String> paused = List.of();

    @BeforeEach
    void setUp() throws Exception {
        FakeRuntime.reset();
        TestAgents.agent(jdbc, catalog, GAP, "Finds research gaps.", List.of("gap.identify"),
                List.of("IDENTIFY_GAPS"), "[]", "research-gap");
        TestAgents.agent(jdbc, catalog, FINDER, "Finds papers.", List.of("paper.search"),
                List.of("DISCOVER_PAPERS"), "[]", "research-discovery");
        // Other test classes leave agents offering paper.search enabled: pause them so the suggestion is FINDER.
        paused = jdbc.sql("""
                UPDATE agents a SET enabled = false
                WHERE a.enabled AND a.id <> :f AND EXISTS (SELECT 1 FROM agent_version_capabilities c
                    WHERE c.agent_version_id = a.current_version_id AND c.capability = 'paper.search')
                RETURNING a.id
                """).param("f", FINDER).query(String.class).list();
        catalog.invalidate();
        owner = TestUsers.signUp(mvc, "handoff");
        MvcResult p = mvc.perform(owner.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"Gaps\",\"researchTopic\":\"rice blast detection\"}"))
                .andExpect(status().isCreated()).andReturn();
        projectId = UUID.fromString(JsonPath.read(body(p), "$.id"));
    }

    @AfterEach
    void resume() {
        if (!paused.isEmpty()) {
            jdbc.sql("UPDATE agents SET enabled = true WHERE id IN (:ids)").param("ids", paused).update();
            catalog.invalidate();
        }
    }

    @Test
    void proposalsAreMappedFilteredAndAcceptedThroughTheNormalStartPath() throws Exception {
        UUID run = completeGapRun(List.of(
                handoff("paper.search", "x".repeat(600), Map.of("query", "rice blast field trials",
                        "from_year", 2021, "max_results", 5000, "bogus", true)),
                handoff("dataset.find", "A dataset would help.", Map.of("query", "rice images")),
                handoff("paper.search", "Second search.", Map.of("topic", "rice blast")),
                handoff("paper.search", "A fourth proposal is over the limit.", Map.of())));
        String expected = FINDER;

        assertThat(jdbc.sql("""
                SELECT count(*) FROM execution_events WHERE execution_id = :e AND event_type = 'handoff.proposed'
                """).param("e", run).query(Integer.class).single()).isEqualTo(3);
        assertThat(jdbc.sql("""
                SELECT payload->>'handoffCount' FROM execution_events
                WHERE execution_id = :e AND payload->>'status' = 'COMPLETED'
                """).param("e", run).query(String.class).single()).isEqualTo("3");

        MvcResult list = mvc.perform(owner.apply(get(handoffs() + "?status=PROPOSED&sourceExecutionId=" + run)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items.length()").value(3)).andReturn();
        List<Map<String, Object>> items = JsonPath.read(body(list), "$.items");
        Map<String, Object> search = byReason(items, "x");
        Map<String, Object> dataset = byReason(items, "A dataset");
        Map<String, Object> second = byReason(items, "Second");
        assertThat(search).containsEntry("suggestedAgentId", expected).containsEntry("sourceAgentId", GAP)
                .containsEntry("neededCapability", "paper.search").containsEntry("reasonIsAgentGenerated", true)
                .containsEntry("proposedInput", Map.of("query", "rice blast field trials", "from_year", 2021));
        assertThat((String) search.get("reason")).hasSize(500);
        assertThat(dataset).containsEntry("suggestedAgentId", null).containsEntry("proposedInput", Map.of());

        // A viewer sees proposals but may not decide them.
        SignedIn viewer = TestUsers.signUp(mvc, "handoff-viewer");
        jdbc.sql("INSERT INTO project_members (project_id, user_id, role) VALUES (:p, :u, 'VIEWER')")
                .param("p", projectId).param("u", viewer.id()).update();
        mvc.perform(viewer.apply(get(handoffs()))).andExpect(status().isOk());
        mvc.perform(viewer.apply(post(handoffs() + "/" + dataset.get("handoffId") + "/decline")))
                .andExpect(status().isForbidden());
        // An outsider learns nothing.
        SignedIn outsider = TestUsers.signUp(mvc, "handoff-outsider");
        mvc.perform(outsider.apply(get(handoffs()))).andExpect(status().isNotFound());

        // Accept: the suggested agent starts with the kept input, in the user's conversation with that agent.
        UUID finderThread = conversation(expected);
        String key = "k-" + UUID.randomUUID();
        MvcResult a = accept(search, key, finderThread, null).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("CREATED")).andReturn();
        UUID target = UUID.fromString(JsonPath.read(body(a), "$.executionId"));
        assertThat(jdbc.sql("SELECT agent_id FROM agent_executions WHERE id = :e").param("e", target)
                .query(String.class).single()).isEqualTo(expected);
        assertThat(jdbc.sql("SELECT input->>'from_year' FROM agent_executions WHERE id = :e").param("e", target)
                .query(String.class).single()).isEqualTo("2021");
        assertThat(jdbc.sql("SELECT status || ':' || target_execution_id FROM handoff_requests WHERE id = :h")
                .param("h", UUID.fromString((String) search.get("handoffId"))).query(String.class).single())
                .isEqualTo("ACCEPTED:" + target);
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'handoff.accept' AND target_id = :h")
                .param("h", search.get("handoffId")).query(Integer.class).single()).isEqualTo(1);

        // The same call again returns the same execution; another key finds the proposal closed.
        accept(search, key, finderThread, null).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.executionId").value(target.toString()));
        accept(search, "k-" + UUID.randomUUID(), finderThread, null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HANDOFF_CLOSED"));

        // Quota: the finder thread already has an active run, so the start path refuses and the proposal stays open.
        accept(second, "k-" + UUID.randomUUID(), finderThread, null).andExpect(status().isTooManyRequests());
        assertThat(stateOf(second)).isEqualTo("PROPOSED");

        // No agent offers the capability: the user must choose one; declining closes it.
        accept(dataset, "k-" + UUID.randomUUID(), finderThread, null).andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("NO_SUGGESTED_AGENT"));
        mvc.perform(owner.apply(post(handoffs() + "/" + dataset.get("handoffId") + "/decline")))
                .andExpect(status().isNoContent());
        mvc.perform(owner.apply(post(handoffs() + "/" + dataset.get("handoffId") + "/decline")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HANDOFF_CLOSED"));
        assertThat(stateOf(dataset)).isEqualTo("DECLINED");

        // After 14 days a proposal is closed, and the sweep marks it EXPIRED.
        jdbc.sql("UPDATE handoff_requests SET created_at = now() - interval '15 days' WHERE id = :h")
                .param("h", UUID.fromString((String) second.get("handoffId"))).update();
        accept(second, "k-" + UUID.randomUUID(), conversation(expected), null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("HANDOFF_CLOSED"));
        assertThat(handoffService.expireOld()).isGreaterThanOrEqualTo(1);
        assertThat(stateOf(second)).isEqualTo("EXPIRED");
        mvc.perform(owner.apply(get(handoffs() + "?status=OPEN"))).andExpect(status().isBadRequest());
    }

    @Test
    void anEditedInputIsValidatedByTheStartPath() throws Exception {
        completeGapRun(List.of(handoff("paper.search", "Search more.", Map.of("query", "rice blast"))));
        MvcResult list = mvc.perform(owner.apply(get(handoffs() + "?status=PROPOSED")))
                .andExpect(status().isOk()).andReturn();
        Map<String, Object> h = JsonPath.<List<Map<String, Object>>>read(body(list), "$.items").getFirst();
        UUID thread = conversation((String) h.get("suggestedAgentId"));
        accept(h, "k-" + UUID.randomUUID(), thread, Map.of("query", "rice blast", "max_results", 0))
                .andExpect(status().isBadRequest());
        assertThat(stateOf(h)).isEqualTo("PROPOSED");
        accept(h, "k-" + UUID.randomUUID(), thread, Map.of("query", "rice blast resistance", "max_results", 10))
                .andExpect(status().isAccepted());
    }

    UUID completeGapRun(List<Map<String, Object>> proposals) throws Exception {
        UUID thread = conversation(GAP);
        MvcResult r = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/executions"))
                        .header("Idempotency-Key", "k-" + UUID.randomUUID()).contentType(MediaType.APPLICATION_JSON)
                        .content(JSON.writeValueAsString(Map.of("agentId", GAP, "conversationId", thread.toString(),
                                "input", Map.of("focus_question", "Where is rice blast detection weak?")))))
                .andExpect(status().isAccepted()).andReturn();
        maintenance.relayOnce();
        UUID run = UUID.fromString(JsonPath.read(body(r), "$.executionId"));
        MvcResult c = internal(post("/internal/v1/executions/" + run + "/attempts")
                .contentType(MediaType.APPLICATION_JSON).content("{\"workerId\":\"handoff-test\"}"))
                .andExpect(status().isCreated()).andReturn();
        String grant = JsonPath.read(body(c), "$.grantToken");
        Map<String, Object> output = Map.of("summary", "No gaps among the sources examined.", "claims", List.of(),
                "limitations", List.of(), "gaps", List.of(), "sources_examined", 0, "external_search_run", false,
                "handoffs", proposals);
        internal(post("/internal/v1/executions/" + run + "/attempts/1/result").header("X-Execution-Grant", grant)
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(Map.of(
                        "status", "COMPLETED", "output", output))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        return run;
    }

    UUID conversation(String agentId) throws Exception {
        MvcResult c = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/conversations"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + agentId + "\",\"title\":\"Thread\"}"))
                .andExpect(status().isCreated()).andReturn();
        return UUID.fromString(JsonPath.read(body(c), "$.id"));
    }

    ResultActions accept(Map<String, Object> h, String key, UUID thread, Map<String, Object> input) throws Exception {
        Map<String, Object> req = new LinkedHashMap<>();
        req.put("conversationId", thread.toString());
        if (input != null) {
            req.put("input", input);
        }
        return mvc.perform(owner.apply(post(handoffs() + "/" + h.get("handoffId") + "/accept"))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(req)));
    }

    String stateOf(Map<String, Object> h) {
        return jdbc.sql("SELECT status FROM handoff_requests WHERE id = :h")
                .param("h", UUID.fromString((String) h.get("handoffId"))).query(String.class).single();
    }

    static Map<String, Object> byReason(List<Map<String, Object>> items, String prefix) {
        return items.stream().filter(i -> ((String) i.get("reason")).startsWith(prefix)).findFirst().orElseThrow();
    }

    static Map<String, Object> handoff(String capability, String reason, Map<String, Object> input) {
        return Map.of("needed_capability", capability, "reason", reason, "proposed_input", input);
    }

    ResultActions internal(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", RUNTIME));
    }

    String handoffs() {
        return "/api/v1/projects/" + projectId + "/handoffs";
    }

    static String body(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString();
    }
}
