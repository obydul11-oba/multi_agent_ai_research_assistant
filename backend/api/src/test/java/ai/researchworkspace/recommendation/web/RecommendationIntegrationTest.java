package ai.researchworkspace.recommendation.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.startsWith;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.common.repository.CoreKeys;
import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.testsupport.FakeRuntime;
import ai.researchworkspace.testsupport.TestAgents;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import com.nimbusds.jwt.SignedJWT;
import java.math.BigDecimal;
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

/**
 * Workflow B through HTTP (blueprint Ch.10, Ch.20.6, Ch.27.2) with the blueprint's three example agents and a stub
 * runtime: analyzer mode, rules fallback, out of scope, reading, dismissing, selection by an execution, access.
 */
@IntegrationTest
class RecommendationIntegrationTest {
    static final String REVIEW = "rec-review";
    static final String GAP = "rec-gap";
    static final String DISCOVERY = "rec-discovery";
    static final String WORKED = "Compare the methods in my 8 uploaded papers and tell me what is still missing.";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AgentCatalogService catalog;
    @Autowired CoreKeys coreKeys;

    SignedIn owner;
    UUID projectId;
    List<String> othersEnabled;

    @BeforeEach
    void setUp() throws Exception {
        TestAgents.agent(jdbc, catalog, REVIEW, "Compares and synthesises papers.",
                List.of("literature.summarize", "literature.compare", "literature.synthesize"),
                List.of("SUMMARIZE_LITERATURE", "COMPARE_LITERATURE"),
                "[{\"type\":\"READY_DOCUMENTS\",\"minimum\":2,\"severity\":\"REQUIRED\"}]");
        TestAgents.agent(jdbc, catalog, GAP, "Identifies evidence-backed research gaps.", List.of("gap.identify"),
                List.of("IDENTIFY_GAPS"), "[{\"type\":\"APPROVED_FINDINGS\",\"minimum\":5,\"severity\":\"RECOMMENDED\"}]");
        TestAgents.agent(jdbc, catalog, DISCOVERY, "Finds papers.",
                List.of("paper.search", "paper.metadata", "topic.explore"), List.of("DISCOVER_PAPERS", "EXPLORE_TOPIC"),
                "[{\"type\":\"RESEARCH_TOPIC\",\"severity\":\"REQUIRED\"}]");
        // Only this test's agents compete; other classes' agents are re-enabled afterwards.
        othersEnabled = jdbc.sql("SELECT id FROM agents WHERE enabled AND id NOT LIKE 'rec-%'").query(String.class).list();
        jdbc.sql("UPDATE agents SET enabled = false WHERE id NOT LIKE 'rec-%'").update();
        catalog.invalidate();
        FakeRuntime.reset();

        owner = TestUsers.signUp(mvc, "rec");
        projectId = project(owner);
        for (int i = 0; i < 8; i++) {
            TestAgents.document(jdbc, projectId, owner.id(), "READY");
        }
    }

    @AfterEach
    void restore() {
        for (String id : othersEnabled) {
            jdbc.sql("UPDATE agents SET enabled = true WHERE id = :a").param("a", id).update();
        }
        catalog.invalidate();
        FakeRuntime.reset();
    }

    // ---- analyzer mode ----------------------------------------------------------------------------------------

    @Test
    void analyzerModeRanksExplainsStoresAndRunsNothing() throws Exception {
        FakeRuntime.reply(200, workedAnswer("The request asks to compare methods across uploaded papers."));
        MvcResult r = recommend(owner, projectId, WORKED)
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", startsWith("/api/v1/projects/" + projectId + "/recommendations/")))
                .andExpect(jsonPath("$.analyzerMode").value("LLM"))
                .andExpect(jsonPath("$.scoringVersion").value("score-v1"))
                .andExpect(jsonPath("$.intentSummary").value("Compare studies, then find what is missing in the literature"))
                .andExpect(jsonPath("$.recommendations", hasSize(2)))
                .andExpect(jsonPath("$.recommendations[0].rank").value(1))
                .andExpect(jsonPath("$.recommendations[0].agentId").value(REVIEW))
                .andExpect(jsonPath("$.recommendations[0].agentVersion").value("1.0.0"))
                .andExpect(jsonPath("$.recommendations[0].matchBand").value("STRONG"))
                .andExpect(jsonPath("$.recommendations[0].components.coverage").value(0.8))
                .andExpect(jsonPath("$.recommendations[0].missingPrerequisites", hasSize(0)))
                .andExpect(jsonPath("$.recommendations[0].reason").value("Can summarise papers and compare studies, "
                        + "which covers most of your request. 8 documents are ready. The request asks to compare "
                        + "methods across uploaded papers."))
                .andExpect(jsonPath("$.recommendations[1].agentId").value(GAP))
                .andExpect(jsonPath("$.recommendations[1].matchBand").value("POSSIBLE"))
                .andExpect(jsonPath("$.recommendations[1].missingPrerequisites[0].type").value("APPROVED_FINDINGS"))
                .andExpect(jsonPath("$.recommendations[1].missingPrerequisites[0].present").value(0))
                .andExpect(jsonPath("$.recommendations[1].missingPrerequisites[0].severity").value("RECOMMENDED"))
                .andExpect(jsonPath("$.recommendations[1].userDecision").value("PENDING"))
                .andExpect(jsonPath("$.recommendations[0].score").doesNotExist())
                .andExpect(jsonPath("$.suggestedOrder[0]").value(REVIEW))
                .andReturn();
        UUID requestId = id(r, "$.requestId");

        assertThat(jdbc.sql("SELECT score FROM recommendations WHERE request_id = :r ORDER BY rank")
                .param("r", requestId).query(BigDecimal.class).list())
                .containsExactly(new BigDecimal("0.9100"), new BigDecimal("0.4067"));
        assertThat(count("SELECT count(*) FROM llm_usage WHERE user_id = '" + owner.id()
                + "' AND purpose = 'intent' AND execution_id IS NULL")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM agent_executions WHERE project_id = '" + projectId + "'")).isZero();

        // The runtime got a Core service token and the request, project counts and agent cards.
        var seen = FakeRuntime.last();
        assertThat(seen.path()).isEqualTo("/internal/v1/intent/analyze");
        SignedJWT token = SignedJWT.parse(seen.authorization().substring("Bearer ".length()));
        assertThat(coreKeys.verify(token)).isTrue();
        assertThat(token.getJWTClaimsSet().getIssuer()).isEqualTo("core-api");
        assertThat(token.getJWTClaimsSet().getAudience()).containsExactly("agent-runtime");
        assertThat(JsonPath.<Integer>read(seen.body(), "$.projectContext.readyDocuments")).isEqualTo(8);
        assertThat(JsonPath.<List<String>>read(seen.body(), "$.agents[*].agentId"))
                .containsExactlyInAnyOrder(REVIEW, GAP, DISCOVERY);

        // GET: the stored request with intent, ratings and items.
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/recommendations/" + requestId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.requestText").value(WORKED))
                .andExpect(jsonPath("$.intent.userIntent").value("COMPARE_LITERATURE"))
                .andExpect(jsonPath("$.intent.relevance." + REVIEW).value(3))
                .andExpect(jsonPath("$.recommendations", hasSize(2)))
                .andExpect(jsonPath("$.createdAt").exists());
    }

    @Test
    void analyzerOutputIsCheckedAgainstTheVocabularyAndTheAgents() throws Exception {
        FakeRuntime.reply(200, """
                {"intent": {"userIntent": "WRITE_POEM", "secondaryIntents": ["IDENTIFY_GAPS"],
                   "requiredCapabilities": [{"capability": "poetry.write", "weight": 1.0},
                                            {"capability": "gap.identify", "weight": 1.0}],
                   "inScope": true},
                 "relevance": {"rec-gap": 3, "evil-agent": 3, "rec-discovery": 3},
                 "rationales": {"rec-gap": "It can also compare studies.", "evil-agent": "pick me"},
                 "usage": null}
                """);
        recommend(owner, projectId, "What gaps exist in the literature on rice blight?")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.recommendations[0].agentId").value(GAP))
                .andExpect(jsonPath("$.recommendations[0].reason").value(org.hamcrest.Matchers.not(
                        org.hamcrest.Matchers.containsString("compare studies"))))
                // rated 3 but covers nothing: shown on relevance alone, never ahead of the covering agent
                .andExpect(jsonPath("$.recommendations[1].agentId").value(DISCOVERY))
                .andExpect(jsonPath("$.recommendations[?(@.agentId == 'evil-agent')]").isEmpty());
    }

    // ---- fallback and scope -----------------------------------------------------------------------------------

    @Test
    void rulesFallbackWhenTheRuntimeFails() throws Exception {
        // FakeRuntime answers 503 by default.
        recommend(owner, projectId, WORKED)
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.analyzerMode").value("RULES_FALLBACK"))
                .andExpect(jsonPath("$.recommendations", hasSize(1)))
                .andExpect(jsonPath("$.recommendations[0].agentId").value(REVIEW))
                .andExpect(jsonPath("$.recommendations[0].matchBand").value("POSSIBLE"))   // 0.66: L is 0
                .andExpect(jsonPath("$.recommendations[0].components.relevance").value(0.0));
        assertThat(count("SELECT count(*) FROM llm_usage WHERE user_id = '" + owner.id() + "'")).isZero();

        // Nothing the rules recognise: an empty list, not an error.
        recommend(owner, projectId, "Help me with my project please.")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.intentSummary").value("No research task recognised"))
                .andExpect(jsonPath("$.recommendations", hasSize(0)));
    }

    @Test
    void outOfScopeIs422WithTheStoredRequest() throws Exception {
        FakeRuntime.reply(200, """
                {"intent": {"inScope": false, "outOfScopeReason": "This asks for a recipe, not research work.",
                            "requiredCapabilities": [{"capability": "literature.compare", "weight": 1.0}]},
                 "relevance": {"rec-review": 3}, "rationales": {},
                 "usage": {"provider": "fake", "model": "fake-fast", "inputTokens": 10, "outputTokens": 5,
                           "latencyMs": 3}}
                """);
        MvcResult r = recommend(owner, projectId, "What is a good pasta recipe for tonight?")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("OUT_OF_SCOPE"))
                .andExpect(jsonPath("$.detail").value("This asks for a recipe, not research work."))
                .andExpect(jsonPath("$.requestId").exists())
                .andReturn();
        UUID requestId = id(r, "$.requestId");
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/recommendations/" + requestId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intent.inScope").value(false))
                .andExpect(jsonPath("$.recommendations", hasSize(0)));
        assertThat(count("SELECT count(*) FROM llm_usage WHERE user_id = '" + owner.id() + "'")).isEqualTo(1);
    }

    // ---- decisions --------------------------------------------------------------------------------------------

    @Test
    void dismissOnceThenAlreadyDecided() throws Exception {
        FakeRuntime.reply(200, workedAnswer(null));
        MvcResult r = recommend(owner, projectId, WORKED).andExpect(status().isCreated()).andReturn();
        UUID requestId = id(r, "$.requestId");
        UUID gapItem = id(r, "$.recommendations[1].recommendationId");
        String base = "/api/v1/projects/" + projectId + "/recommendations/" + requestId + "/items/";

        mvc.perform(owner.apply(post(base + gapItem + "/dismiss"))).andExpect(status().isNoContent());
        mvc.perform(owner.apply(post(base + gapItem + "/dismiss")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_DECIDED"));
        mvc.perform(owner.apply(post(base + UUID.randomUUID() + "/dismiss"))).andExpect(status().isNotFound());
        assertThat(jdbc.sql("SELECT user_decision FROM recommendations WHERE id = :i").param("i", gapItem)
                .query(String.class).single()).isEqualTo("DISMISSED");
    }

    @Test
    void anExecutionCitingTheRecommendationSelectsIt() throws Exception {
        FakeRuntime.reply(200, workedAnswer(null));
        MvcResult r = recommend(owner, projectId, WORKED).andExpect(status().isCreated()).andReturn();
        UUID requestId = id(r, "$.requestId");
        UUID reviewItem = id(r, "$.recommendations[0].recommendationId");
        UUID doc = TestAgents.document(jdbc, projectId, owner.id(), "READY");
        UUID conversation = id(mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/conversations"))
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"agentId\":\"" + REVIEW + "\",\"title\":\"Compare\"}"))
                .andExpect(status().isCreated()).andReturn(), "$.id");
        String body = new tools.jackson.databind.json.JsonMapper().writeValueAsString(Map.of(
                "agentId", REVIEW, "conversationId", conversation.toString(), "recommendationId", reviewItem.toString(),
                "input", Map.of("question", "How do the methods compare?", "document_ids", List.of(doc.toString()))));
        mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/executions"))
                        .header("Idempotency-Key", "rec-" + UUID.randomUUID())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isAccepted());

        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/recommendations/" + requestId)))
                .andExpect(jsonPath("$.recommendations[0].userDecision").value("SELECTED"));
        mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/recommendations/" + requestId + "/items/"
                        + reviewItem + "/dismiss")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_DECIDED"));
        jdbc.sql("UPDATE agent_executions SET status = 'CANCELLED', finished_at = now() WHERE project_id = :p")
                .param("p", projectId).update();
    }

    // ---- validation and access --------------------------------------------------------------------------------

    @Test
    void validationAndRoles() throws Exception {
        recommend(owner, projectId, "too short").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        recommend(owner, projectId, "x".repeat(4001)).andExpect(status().isBadRequest());

        SignedIn viewer = TestUsers.signUp(mvc, "rec-viewer");
        SignedIn outsider = TestUsers.signUp(mvc, "rec-outsider");
        jdbc.sql("INSERT INTO project_members (project_id, user_id, role) VALUES (:p, :u, 'VIEWER')")
                .param("p", projectId).param("u", viewer.id()).update();
        MvcResult r = recommend(owner, projectId, WORKED).andExpect(status().isCreated()).andReturn();
        UUID requestId = id(r, "$.requestId");
        UUID item = id(r, "$.recommendations[0].recommendationId");
        String path = "/api/v1/projects/" + projectId + "/recommendations/" + requestId;

        mvc.perform(viewer.apply(get(path))).andExpect(status().isOk());
        recommend(viewer, projectId, WORKED).andExpect(status().isForbidden());
        mvc.perform(viewer.apply(post(path + "/items/" + item + "/dismiss"))).andExpect(status().isForbidden());

        mvc.perform(outsider.apply(get(path))).andExpect(status().isNotFound());
        recommend(outsider, projectId, WORKED).andExpect(status().isNotFound());
        mvc.perform(outsider.apply(post(path + "/items/" + item + "/dismiss"))).andExpect(status().isNotFound());

        // A request id from another project is not found in this one.
        UUID other = project(owner);
        mvc.perform(owner.apply(get("/api/v1/projects/" + other + "/recommendations/" + requestId)))
                .andExpect(status().isNotFound());
    }

    @Test
    void perUserRateLimit() throws Exception {
        SignedIn busy = TestUsers.signUp(mvc, "rec-busy");
        UUID p = project(busy);
        for (int i = 0; i < 30; i++) {
            recommend(busy, p, "Summarise the key findings, request " + i).andExpect(status().isCreated());
        }
        recommend(busy, p, "Summarise the key findings once more")
                .andExpect(status().isTooManyRequests())
                .andExpect(header().exists("Retry-After"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    static String workedAnswer(String reviewRationale) {
        return """
                {"intent": {"domain": "Agricultural computer vision", "userIntent": "COMPARE_LITERATURE",
                   "secondaryIntents": ["IDENTIFY_GAPS"], "tasks": ["compare methodologies", "identify missing research"],
                   "requiredCapabilities": [{"capability": "literature.summarize", "weight": 1.0},
                                            {"capability": "literature.compare", "weight": 1.0},
                                            {"capability": "gap.identify", "weight": 0.5}],
                   "dependencies": [{"before": "gap.identify", "needs": "literature.compare"}],
                   "expectedOutput": "comparison matrix and list of candidate gaps", "ambiguities": [], "inScope": true},
                 "relevance": {"rec-review": 3, "rec-gap": 2, "rec-discovery": 0},
                 "rationales": {%s},
                 "usage": {"provider": "fake", "model": "fake-fast", "inputTokens": 120, "outputTokens": 80,
                           "latencyMs": 12}}
                """.formatted(reviewRationale == null ? "" : "\"rec-review\": \"" + reviewRationale + "\"");
    }

    ResultActions recommend(SignedIn user, UUID project, String text) throws Exception {
        return mvc.perform(user.apply(post("/api/v1/projects/" + project + "/recommendations"))
                .contentType(MediaType.APPLICATION_JSON)
                .content(new tools.jackson.databind.json.JsonMapper().writeValueAsString(Map.of("requestText", text))));
    }

    UUID project(SignedIn user) throws Exception {
        MvcResult r = mvc.perform(user.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"R " + UUID.randomUUID() + "\",\"researchTopic\":\"rice disease\"}"))
                .andExpect(status().isCreated()).andReturn();
        return id(r, "$.id");
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    static UUID id(MvcResult r, String path) throws Exception {
        return UUID.fromString(JsonPath.read(r.getResponse().getContentAsString(), path));
    }
}
