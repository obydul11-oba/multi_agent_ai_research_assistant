package ai.researchworkspace.agent.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.testsupport.ServiceTokens;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import java.time.Duration;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** U04 end to end: internal auth, tool and agent publishing, activation, the public catalog. */
@IntegrationTest
class CatalogIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AgentCatalogService catalog;

    String agentId;
    SignedIn user;

    static MockHttpServletRequestBuilder asCi(MockHttpServletRequestBuilder r) {
        return r.header("Authorization", "Bearer " + ServiceTokens.ciPublisher()).contentType(MediaType.APPLICATION_JSON);
    }

    static String tools() {
        return """
                {"tools":[
                 {"id":"knowledge_search","name":"Knowledge search","description":"Hybrid search","version":"1.0.0",
                  "sideEffect":"READ_PROJECT","inputSchema":{"type":"object"},"outputSchema":{"type":"object"},
                  "timeoutMs":10000,"rateLimitPerMin":120,"enabled":true},
                 {"id":"web_search","name":"Web search","description":"Snippets","version":"1.0.0",
                  "sideEffect":"READ_EXTERNAL","inputSchema":{"type":"object"},"outputSchema":{"type":"object"},
                  "timeoutMs":15000,"rateLimitPerMin":30,"enabled":false}]}""";
    }

    String agent(String sha, String tool) {
        return """
                {"agents":[{"id":"%s","version":"1.0.0","name":"Test Review Agent","description":"Compares papers.",
                  "role":"Careful reviewer.","instructions":"SECRET-INSTRUCTIONS do not leak",
                  "capabilities":["literature.summarize","literature.compare"],"taskTypes":["COMPARE_LITERATURE"],
                  "tools":{"knowledge_search":10,"%s":5},
                  "model":{"model_alias":"reasoning","temperature":0.2,"max_output_tokens":8000},
                  "execution":{"timeout_s":600,"max_attempts":3,"max_tool_rounds":4,"max_repairs":1,"token_budget":250000},
                  "prerequisites":[{"type":"READY_DOCUMENTS","minimum":2,"severity":"REQUIRED"}],
                  "inputSchema":{"type":"object","properties":{"question":{"type":"string"}}},
                  "outputSchema":{"type":"object"},"manifestSha256":"%s"}]}"""
                .formatted(agentId, tool, sha);
    }

    @BeforeEach
    void setUp() throws Exception {
        agentId = "test-agent-" + UUID.randomUUID().toString().substring(0, 8);
        user = TestUsers.signUp(mvc, "catalog");
        jdbc.sql("UPDATE tools SET enabled = (id <> 'web_search') WHERE id IN ('knowledge_search','web_search')").update();
        catalog.invalidate();
    }

    @Test
    void internalApiNeedsAValidServiceTokenWithTheRightScope() throws Exception {
        mvc.perform(post("/internal/v1/admin/tool-manifests").contentType(MediaType.APPLICATION_JSON).content(tools()))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        String wrongKey = ServiceTokens.mint("other-service", "ci-publisher", "catalog:publish", "core-internal",
                Instant.now(), Duration.ofMinutes(1));
        mvc.perform(post("/internal/v1/admin/tool-manifests").header("Authorization", "Bearer " + wrongKey)
                        .contentType(MediaType.APPLICATION_JSON).content(tools()))
                .andExpect(status().isUnauthorized());
        String noScope = ServiceTokens.mint("ci-publisher", "ci-publisher", "runtime", "core-internal",
                Instant.now(), Duration.ofMinutes(1));
        mvc.perform(post("/internal/v1/admin/tool-manifests").header("Authorization", "Bearer " + noScope)
                        .contentType(MediaType.APPLICATION_JSON).content(tools()))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        // A browser session is not a service identity.
        mvc.perform(user.apply(post("/internal/v1/admin/tool-manifests")).contentType(MediaType.APPLICATION_JSON)
                        .content(tools()))
                .andExpect(status().isUnauthorized());
        // A service token is not a browser session.
        mvc.perform(get("/api/v1/agents").header("Authorization", "Bearer " + ServiceTokens.ciPublisher()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void publishActivateAndServeTheCatalog() throws Exception {
        mvc.perform(asCi(post("/internal/v1/admin/tool-manifests")).content(tools())).andExpect(status().isOk());
        mvc.perform(asCi(post("/internal/v1/admin/tool-manifests")).content(tools()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.created").value(0)).andExpect(jsonPath("$.updated").value(0))
                .andExpect(jsonPath("$.unchanged").value(2));

        // Unknown tool and unknown capability are rejected before anything is written.
        mvc.perform(asCi(post("/internal/v1/admin/agent-manifests")).content(agent("a".repeat(64), "shell_exec")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("INVALID_MANIFEST"));

        String sha = "c".repeat(64);
        mvc.perform(asCi(post("/internal/v1/admin/agent-manifests")).content(agent(sha, "web_search")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.results[0].outcome").value("CREATED"));
        mvc.perform(asCi(post("/internal/v1/admin/agent-manifests")).content(agent(sha, "web_search")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.results[0].outcome").value("UNCHANGED"));
        mvc.perform(asCi(post("/internal/v1/admin/agent-manifests")).content(agent("d".repeat(64), "web_search")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("VERSION_IMMUTABLE"));
        assertThat(jdbc.sql("SELECT task_types::text FROM agent_versions WHERE agent_id = :a")
                .param("a", agentId).query(String.class).single()).isEqualTo("{COMPARE_LITERATURE}");

        // Published but not enabled: invisible.
        mvc.perform(user.apply(get("/api/v1/agents/" + agentId))).andExpect(status().isNotFound());

        mvc.perform(asCi(post("/internal/v1/admin/agents/" + agentId + "/activate")).content("{\"version\":\"1.0.0\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(true));
        String list = mvc.perform(user.apply(get("/api/v1/agents"))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(list).contains(agentId).doesNotContain("SECRET-INSTRUCTIONS");

        mvc.perform(user.apply(get("/api/v1/agents/" + agentId)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value("1.0.0"))
                .andExpect(jsonPath("$.outputSchemaId").value(agentId + "/1"))
                .andExpect(jsonPath("$.inputSchema.properties.question.type").value("string"))
                .andExpect(jsonPath("$.tools.length()").value(1))     // web_search is disabled in the catalog
                .andExpect(jsonPath("$.tools[0]").value("knowledge_search"))
                .andExpect(jsonPath("$.prerequisites[0].type").value("READY_DOCUMENTS"))
                .andExpect(jsonPath("$.instructions").doesNotExist())
                .andExpect(jsonPath("$.role").doesNotExist());
        mvc.perform(user.apply(get("/api/v1/agents/" + agentId + "/capabilities")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.capabilities[0].id").value("literature.compare"))
                .andExpect(jsonPath("$.capabilities[0].label").value("Compare studies"));

        // Operator enables web_search: the agent's effective tools grow.
        mvc.perform(asCi(post("/internal/v1/admin/tools/web_search/enable"))).andExpect(status().isNoContent());
        mvc.perform(user.apply(get("/api/v1/agents/" + agentId))).andExpect(jsonPath("$.tools.length()").value(2));

        // Disabling the agent removes it at once.
        mvc.perform(asCi(post("/internal/v1/admin/agents/" + agentId + "/disable"))).andExpect(status().isNoContent());
        mvc.perform(user.apply(get("/api/v1/agents/" + agentId))).andExpect(status().isNotFound());

        assertThat(jdbc.sql("SELECT action FROM audit_log WHERE target_id = :a ORDER BY id").param("a", agentId)
                .query(String.class).list()).containsExactly("agent.publish", "agent.activate", "agent.disable");
    }
}
