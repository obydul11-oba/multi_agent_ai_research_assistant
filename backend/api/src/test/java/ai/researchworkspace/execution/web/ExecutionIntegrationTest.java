package ai.researchworkspace.execution.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.asyncDispatch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.request;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.execution.service.ExecutionMaintenance;
import ai.researchworkspace.testsupport.ServiceTokens;
import ai.researchworkspace.testsupport.TestAgents;
import ai.researchworkspace.testsupport.TestUsers;
import ai.researchworkspace.testsupport.TestUsers.SignedIn;
import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.Range;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/**
 * Execution backend end to end through HTTP (blueprint Ch.13, Ch.19.4-19.7, Ch.20.7, Ch.20.12), with the worker
 * played by the test: start, idempotency, outbox relay to Redis Streams, claim, grant, heartbeat, events, tool logs,
 * usage, result validation and persistence, retries, questions, cancellation, reaper, sweeper, resume, quotas, SSE.
 */
@IntegrationTest
class ExecutionIntegrationTest {
    static final String RUNTIME = "Bearer " + ServiceTokens.agentRuntime();
    static final String GRANT = "X-Execution-Grant";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired AgentCatalogService catalog;
    @Autowired ExecutionMaintenance maintenance;
    @Autowired StringRedisTemplate redis;

    SignedIn owner;
    UUID projectId;
    UUID conversationId;
    UUID doc;

    @BeforeEach
    void setUp() throws Exception {
        TestAgents.seed(jdbc, catalog);
        owner = TestUsers.signUp(mvc, "exec");
        projectId = project(owner);
        doc = TestAgents.document(jdbc, projectId, owner.id(), "READY");
        conversationId = conversation(owner, projectId, TestAgents.AGENT);
    }

    // ---- happy path -------------------------------------------------------------------------------------------

    @Test
    void startRelayClaimEventsResultAndRead() throws Exception {
        String key = "key-" + UUID.randomUUID();
        MvcResult started = start(owner, projectId, conversationId, key, input())
                .andExpect(status().isAccepted())
                .andExpect(header().string("Location", org.hamcrest.Matchers.startsWith("/api/v1/executions/")))
                .andExpect(jsonPath("$.status").value("CREATED"))
                .andReturn();
        UUID id = id(started, "$.executionId");
        assertThat(JsonPath.<String>read(body(started), "$.eventsUrl")).isEqualTo("/api/v1/executions/" + id + "/events");

        // Idempotency: same key and body -> same execution; same key, other body -> 422.
        start(owner, projectId, conversationId, key, input()).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.executionId").value(id.toString()));
        start(owner, projectId, conversationId, key, input("A different question entirely?"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REUSED"));
        assertThat(count("SELECT count(*) FROM agent_executions WHERE requested_by = '" + owner.id() + "'")).isEqualTo(1);

        // Relay: publishes {type, executionId, schema} to rw:agent-commands, then CREATED -> QUEUED.
        maintenance.relayOnce();
        assertThat(statusOf(id)).isEqualTo("QUEUED");
        var entries = redis.opsForStream().range("rw:agent-commands", Range.unbounded());
        assertThat(entries).anySatisfy(r -> {
            assertThat(r.getValue()).containsEntry("executionId", id.toString()).containsEntry("type", "RUN")
                    .containsEntry("schema", "1");
        });

        // Claim: 201 with spec + grant; a second claim is refused while the attempt runs.
        MvcResult claim = claim(id).andExpect(status().isCreated())
                .andExpect(jsonPath("$.spec.execution_id").value(id.toString()))
                .andExpect(jsonPath("$.spec.attempt_no").value(1))
                .andExpect(jsonPath("$.spec.project_id").value(projectId.toString()))
                .andExpect(jsonPath("$.spec.agent_id").value(TestAgents.AGENT))
                .andExpect(jsonPath("$.spec.granted_tools.test_search").value(10))
                .andExpect(jsonPath("$.spec.token_budget").value(250000))
                .andExpect(jsonPath("$.userAnswer").doesNotExist())
                .andReturn();
        String grant = JsonPath.read(body(claim), "$.grantToken");
        claim(id).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_CLAIMABLE"));
        assertThat(statusOf(id)).isEqualTo("RUNNING");

        // Attempt-scoped calls need the grant.
        internal(post(cb(id, 1, "heartbeat"))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("GRANT_INVALID"));
        internal(post(cb(id, 1, "heartbeat")).header(GRANT, grant)).andExpect(status().isOk())
                .andExpect(jsonPath("$.cancelRequested").value(false));
        internal(post(cb(id, 1, "events")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"execution.stage\",\"data\":{\"name\":\"retrieving_context\",\"documentsDone\":1,\"documentsTotal\":1}}"))
                .andExpect(status().isCreated());
        internal(post(cb(id, 1, "events")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"execution.status\",\"data\":{\"status\":\"COMPLETED\"}}"))
                .andExpect(status().isBadRequest());
        // A tool event keeps the tool's name and outcome only (Ch.20.12), whatever else the worker sends.
        internal(post(cb(id, 1, "events")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"execution.tool\",\"data\":{\"tool\":\"test_search\",\"outcome\":\"OK\","
                        + "\"arguments\":{\"query\":\"secret\"}}}"))
                .andExpect(status().isCreated());
        internal(post(cb(id, 1, "events")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON)
                .content("{\"type\":\"execution.tool\",\"data\":{\"outcome\":\"OK\"}}"))
                .andExpect(status().isBadRequest());
        assertThat(jdbc.sql("SELECT payload::text FROM execution_events WHERE execution_id = :e AND "
                        + "event_type = 'execution.tool'").param("e", id).query(String.class).single())
                .contains("test_search").doesNotContain("secret");
        String log = "{\"items\":[{\"callId\":\"c1\",\"toolId\":\"test_search\",\"outcome\":\"OK\","
                + "\"argsRedacted\":{\"query\":\"x\"},\"latencyMs\":12}]}";
        internal(post(cb(id, 1, "tool-logs")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON).content(log))
                .andExpect(status().isNoContent());
        internal(post(cb(id, 1, "tool-logs")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON).content(log))
                .andExpect(status().isNoContent());   // idempotent per call id
        internal(post(cb(id, 1, "tool-logs")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON)
                .content(log.replace("test_search", "web_search").replace("c1", "c2")))
                .andExpect(status().isBadRequest());  // not granted
        internal(post(cb(id, 1, "usage")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON)
                .content("{\"items\":[{\"purpose\":\"agent\",\"provider\":\"fake\",\"model\":\"fake-fast\","
                        + "\"inputTokens\":300,\"outputTokens\":200,\"costMicroUsd\":0}]}"))
                .andExpect(status().isNoContent());
        assertThat(count("SELECT count(*) FROM tool_execution_logs WHERE execution_id = '" + id + "'")).isEqualTo(1);
        assertThat(count("SELECT count(*) FROM llm_usage WHERE execution_id = '" + id + "' AND user_id = '"
                + owner.id() + "'")).isEqualTo(1);

        // Result: validated, stored, COMPLETED; delivering it again is idempotent.
        String result = "{\"status\":\"COMPLETED\",\"output\":" + OUTPUT + ",\"validationNotes\":[\"n1\"],"
                + "\"contextManifest\":{\"chunkIds\":[]}}";
        internal(post(cb(id, 1, "result")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON).content(result))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        internal(post(cb(id, 1, "result")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON).content(result))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("COMPLETED"));
        internal(post(cb(id, 1, "heartbeat")).header(GRANT, grant)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ATTEMPT_SUPERSEDED"));

        mvc.perform(owner.apply(get("/api/v1/executions/" + id))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("COMPLETED"))
                .andExpect(jsonPath("$.attemptCount").value(1))
                .andExpect(jsonPath("$.output.schemaId").value("test-review/1"))
                .andExpect(jsonPath("$.output.payload.summary").value("Two papers compared."))
                .andExpect(jsonPath("$.output.reuseStatus").value("NOT_SHARED"))
                .andExpect(jsonPath("$.output.renderedMarkdown").value(org.hamcrest.Matchers.containsString("## Summary")))
                .andExpect(jsonPath("$.error").doesNotExist());
        // The agent's summary is posted to the conversation (Ch.13.1 step 15).
        mvc.perform(owner.apply(get("/api/v1/conversations/" + conversationId + "/messages")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].authorType").value("AGENT"))
                .andExpect(jsonPath("$.items[0].executionId").value(id.toString()));
        // History and reuse approval.
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/executions?status=COMPLETED")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].executionId").value(id.toString()));
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/executions?status=BOGUS")))
                .andExpect(status().isBadRequest());
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/executions?conversationId=" + conversationId)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items[0].executionId").value(id.toString()));
        mvc.perform(owner.apply(get("/api/v1/projects/" + projectId + "/executions?conversationId=" + UUID.randomUUID())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.items").isEmpty());
        // Timeline and spend for the execution monitor (Ch.21.2 #10).
        mvc.perform(owner.apply(get("/api/v1/executions/" + id + "/timeline"))).andExpect(status().isOk())
                .andExpect(jsonPath("$.events.length()").value(6))
                .andExpect(jsonPath("$.events[4].payload.tool").value("test_search"))
                .andExpect(jsonPath("$.events[3].type").value("execution.stage"))
                .andExpect(jsonPath("$.events[3].payload.name").value("retrieving_context"))
                .andExpect(jsonPath("$.truncated").value(false))
                .andExpect(jsonPath("$.usage.llmCalls").value(1))
                .andExpect(jsonPath("$.usage.inputTokens").value(300))
                .andExpect(jsonPath("$.usage.outputTokens").value(200))
                .andExpect(jsonPath("$.usage.toolCalls").value(1));
        SignedIn stranger = TestUsers.signUp(mvc, "exec-stranger");
        mvc.perform(stranger.apply(get("/api/v1/executions/" + id + "/timeline"))).andExpect(status().isNotFound());
        mvc.perform(owner.apply(post("/api/v1/executions/" + id + "/output/reuse"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.reuseStatus").value("APPROVED"));
        mvc.perform(owner.apply(post("/api/v1/executions/" + id + "/cancel")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("ALREADY_FINISHED"));

        // The event log, in order, as SSE replays it.
        assertThat(jdbc.sql("SELECT event_type || ':' || coalesce(payload->>'status', payload->>'name', '') FROM execution_events WHERE execution_id = :e ORDER BY seq")
                .param("e", id).query(String.class).list()).containsExactly(
                "execution.status:CREATED", "execution.status:QUEUED", "execution.status:RUNNING",
                "execution.stage:retrieving_context", "execution.tool:", "execution.status:COMPLETED");
        MvcResult sse = mvc.perform(owner.apply(get("/api/v1/executions/" + id + "/events"))
                        .accept(MediaType.TEXT_EVENT_STREAM).header("Last-Event-ID", "2"))
                .andExpect(request().asyncStarted()).andReturn();
        mvc.perform(asyncDispatch(sse)).andExpect(status().isOk());
        String stream = sse.getResponse().getContentAsString();
        assertThat(stream).doesNotContain("id:1\n").doesNotContain("id:2\n")
                .contains("id:3\nevent:execution.status\ndata: {\"status\":\"RUNNING\"")
                .contains("event:execution.stage").contains("id:6\nevent:execution.status");
        assertThat(sse.getResponse().getHeader("X-Accel-Buffering")).isEqualTo("no");
    }

    // ---- validation and quotas --------------------------------------------------------------------------------

    @Test
    void startValidation() throws Exception {
        mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/executions"))
                        .contentType(MediaType.APPLICATION_JSON).content(startBody(conversationId, input())))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("IDEMPOTENCY_KEY_REQUIRED"));
        start(owner, projectId, conversationId, key(), Map.of("question", "short", "document_ids", List.of(doc.toString())))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        // Unknown field: the schema is closed.
        start(owner, projectId, conversationId, key(), Map.of("question", "How do the methods compare?",
                "document_ids", List.of(doc.toString()), "extra", 1))
                .andExpect(status().isBadRequest());
        // A document of another project, and one that is not ready.
        SignedIn other = TestUsers.signUp(mvc, "other");
        UUID foreign = TestAgents.document(jdbc, project(other), other.id(), "READY");
        start(owner, projectId, conversationId, key(), input("How do the methods compare?", foreign))
                .andExpect(status().isBadRequest());
        UUID pending = TestAgents.document(jdbc, projectId, owner.id(), "PROCESSING");
        start(owner, projectId, conversationId, key(), input("How do the methods compare?", pending))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PREREQUISITE_MISSING"));
        // Disabled agent, wrong agent for the conversation, someone else's conversation.
        mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/executions")).header("Idempotency-Key", key())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(startBody(conversationId, input()).replace(TestAgents.AGENT, TestAgents.DISABLED)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("AGENT_UNAVAILABLE"));
        start(owner, projectId, UUID.randomUUID(), key(), input()).andExpect(status().isNotFound());
        // No ready document at all: the prerequisite blocks (input names none, so the schema check fails first; use
        // a fresh project with a document that is only uploaded).
        UUID empty = project(owner);
        UUID conv = conversation(owner, empty, TestAgents.AGENT);
        UUID uploaded = TestAgents.document(jdbc, empty, owner.id(), "UPLOADED");
        start(owner, empty, conv, key(), input("How do the methods compare?", uploaded))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("PREREQUISITE_MISSING"));
        assertThat(count("SELECT count(*) FROM agent_executions WHERE requested_by = '" + owner.id() + "'")).isZero();
    }

    @Test
    void quotasPerUserPerConversationAndCostCap() throws Exception {
        start(owner, projectId, conversationId, key(), input()).andExpect(status().isAccepted());
        // Same conversation: one unfinished execution at a time.
        start(owner, projectId, conversationId, key(), input()).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("CONCURRENCY_LIMIT"));
        for (int i = 0; i < 2; i++) {
            start(owner, projectId, conversation(owner, projectId, TestAgents.AGENT), key(), input())
                    .andExpect(status().isAccepted());
        }
        // Fourth active execution of the user.
        start(owner, projectId, conversation(owner, projectId, TestAgents.AGENT), key(), input())
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("CONCURRENCY_LIMIT"));

        SignedIn spender = TestUsers.signUp(mvc, "spender");
        UUID p = project(spender);
        UUID d = TestAgents.document(jdbc, p, spender.id(), "READY");
        jdbc.sql("""
                INSERT INTO llm_usage (user_id, purpose, provider, model, input_tokens, output_tokens, cost_micro_usd,
                    latency_ms) VALUES (:u, 'agent', 'anthropic', 'm', 1, 1, 5000000, 1)
                """).param("u", spender.id()).update();
        start(spender, p, conversation(spender, p, TestAgents.AGENT), key(), input("How do the methods compare?", d))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("COST_CAP"));
    }

    @Test
    void viewerCanReadButNotStartOrCancel() throws Exception {
        UUID id = startedAndQueued();
        SignedIn viewer = TestUsers.signUp(mvc, "viewer");
        jdbc.sql("INSERT INTO project_members (project_id, user_id, role) VALUES (:p, :u, 'VIEWER')")
                .param("p", projectId).param("u", viewer.id()).update();
        mvc.perform(viewer.apply(get("/api/v1/executions/" + id))).andExpect(status().isOk());
        mvc.perform(viewer.apply(post("/api/v1/executions/" + id + "/cancel")))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("INSUFFICIENT_ROLE"));
        start(viewer, projectId, conversationId, key(), input()).andExpect(status().isForbidden());
    }

    // ---- failures, retries, questions, cancellation -----------------------------------------------------------

    @Test
    void transientFailureRetriesWithBackoffThenInputFailureFailsAndResumeCreatesNewRun() throws Exception {
        UUID id = startedAndQueued();
        String g1 = grant(claim(id).andExpect(status().isCreated()).andReturn());
        result(id, 1, g1, "{\"status\":\"FAILED\",\"errorClass\":\"TRANSIENT\",\"errorCode\":\"LLM_429\","
                + "\"retryable\":true,\"retryAfterSeconds\":30}").andExpect(jsonPath("$.status").value("QUEUED"));
        // The retry waits in the outbox (Retry-After 30 s beats the ~10 s backoff).
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = '" + id
                + "' AND published_at IS NULL AND available_at > now() + interval '25 seconds'")).isEqualTo(1);
        maintenance.relayOnce();
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = '" + id + "' AND published_at IS NULL"))
                .isEqualTo(1);
        jdbc.sql("UPDATE outbox_events SET available_at = now() WHERE aggregate_id = :e AND published_at IS NULL")
                .param("e", id).update();
        maintenance.relayOnce();

        String g2 = grant(claim(id).andExpect(jsonPath("$.spec.attempt_no").value(2)).andReturn());
        // The old attempt's grant no longer works for anything.
        result(id, 1, g1, "{\"status\":\"COMPLETED\",\"output\":" + OUTPUT + "}").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("RUNNING"));   // attempt 1 already ended: idempotent no-op
        result(id, 2, g1, "{\"status\":\"COMPLETED\",\"output\":" + OUTPUT + "}").andExpect(status().isForbidden());
        result(id, 2, g2, "{\"status\":\"FAILED\",\"errorClass\":\"INPUT\",\"errorCode\":\"NO_PASSAGES\","
                + "\"errorMessage\":\"No passages found\"}").andExpect(jsonPath("$.status").value("FAILED"));
        mvc.perform(owner.apply(get("/api/v1/executions/" + id))).andExpect(jsonPath("$.status").value("FAILED"))
                .andExpect(jsonPath("$.error.code").value("NO_PASSAGES"))
                .andExpect(jsonPath("$.error.message").value("No passages found"))
                .andExpect(jsonPath("$.attemptCount").value(2));

        String key = key();
        MvcResult resumed = mvc.perform(owner.apply(post("/api/v1/executions/" + id + "/resume")).header("Idempotency-Key", key))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.resumedFromId").value(id.toString()))
                .andExpect(jsonPath("$.status").value("CREATED")).andReturn();
        UUID next = id(resumed, "$.executionId");
        mvc.perform(owner.apply(post("/api/v1/executions/" + id + "/resume")).header("Idempotency-Key", key))
                .andExpect(jsonPath("$.executionId").value(next.toString()));
        mvc.perform(owner.apply(post("/api/v1/executions/" + next + "/resume")).header("Idempotency-Key", key()))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_RESUMABLE"));
        maintenance.relayOnce();
        // Same version and input: the worker may copy the failed run's checkpoint thread.
        claim(next).andExpect(jsonPath("$.resumeCheckpointOf").value(id.toString()))
                .andExpect(jsonPath("$.spec.attempt_no").value(1));
    }

    @Test
    void invalidOutputRetriesOnceThenFails() throws Exception {
        UUID id = startedAndQueued();
        String bad = "{\"status\":\"COMPLETED\",\"output\":" + OUTPUT.replace("\"claims\":[]",
                "\"claims\":[{\"statement\":\"A claim.\",\"finding_type\":\"SUPPORTED\",\"evidence\":[{\"chunk_id\":\""
                        + UUID.randomUUID() + "\",\"quote\":\"a quote that is long enough\"}]}]") + "}";
        result(id, 1, grant(claim(id).andReturn()), bad).andExpect(jsonPath("$.status").value("QUEUED"));
        assertThat(jdbc.sql("SELECT error_detail->>'problems' FROM execution_attempts WHERE execution_id = :e AND attempt_no = 1")
                .param("e", id).query(String.class).single()).contains("outside this project");
        releaseDelayed(id);
        result(id, 2, grant(claim(id).andReturn()), "{\"status\":\"COMPLETED\",\"output\":{\"summary\":\"x\"}}")
                .andExpect(jsonPath("$.status").value("FAILED"));
        assertThat(errorCode(id)).isEqualTo("OUTPUT_INVALID");
    }

    @Test
    void questionAnswerAndResumeWithTheAnswer() throws Exception {
        UUID id = startedAndQueued();
        result(id, 1, grant(claim(id).andReturn()),
                "{\"status\":\"WAITING_FOR_USER\",\"question\":{\"question\":\"Rice or wheat?\"}}")
                .andExpect(jsonPath("$.status").value("WAITING_FOR_USER"));
        mvc.perform(owner.apply(get("/api/v1/executions/" + id)))
                .andExpect(jsonPath("$.pendingQuestion.question").value("Rice or wheat?"));
        claim(id).andExpect(status().isConflict());
        mvc.perform(owner.apply(post("/api/v1/executions/" + id + "/answer")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"answer\":\"Rice only; exclude wheat.\"}"))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("QUEUED"));
        mvc.perform(owner.apply(post("/api/v1/executions/" + id + "/answer")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"answer\":\"again\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_WAITING"));
        maintenance.relayOnce();
        claim(id).andExpect(status().isCreated()).andExpect(jsonPath("$.userAnswer").value("Rice only; exclude wheat."))
                .andExpect(jsonPath("$.spec.attempt_no").value(2));
        assertThat(jdbc.sql("SELECT status FROM execution_attempts WHERE execution_id = :e AND attempt_no = 1")
                .param("e", id).query(String.class).single()).isEqualTo("SUSPENDED");
    }

    @Test
    void cancellation() throws Exception {
        // QUEUED: immediate; a claim is then refused.
        UUID queued = startedAndQueued();
        mvc.perform(owner.apply(post("/api/v1/executions/" + queued + "/cancel")))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("CANCELLED"));
        claim(queued).andExpect(status().isConflict());

        // RUNNING: recorded; the heartbeat reports it; a late result is kept but the run ends CANCELLED.
        UUID running = startedAndQueued(conversation(owner, projectId, TestAgents.AGENT));
        String g = grant(claim(running).andReturn());
        mvc.perform(owner.apply(post("/api/v1/executions/" + running + "/cancel")))
                .andExpect(status().isAccepted()).andExpect(jsonPath("$.status").value("RUNNING"))
                .andExpect(jsonPath("$.cancelRequested").value(true));
        assertThat(redis.hasKey("rw:cancel:" + running)).isTrue();
        internal(post(cb(running, 1, "heartbeat")).header(GRANT, g)).andExpect(jsonPath("$.cancelRequested").value(true));
        result(running, 1, g, "{\"status\":\"COMPLETED\",\"output\":" + OUTPUT + "}")
                .andExpect(jsonPath("$.status").value("CANCELLED"));
        mvc.perform(owner.apply(get("/api/v1/executions/" + running))).andExpect(jsonPath("$.status").value("CANCELLED"))
                .andExpect(jsonPath("$.output.payload.summary").value("Two papers compared."));
        mvc.perform(owner.apply(post("/api/v1/executions/" + running + "/output/reuse"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVE\"}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("NOT_COMPLETED"));
    }

    // ---- maintenance ------------------------------------------------------------------------------------------

    @Test
    void reaperRequeuesAfterLeaseExpiryAndFencesTheZombie() throws Exception {
        UUID id = startedAndQueued();
        String g = grant(claim(id).andReturn());
        jdbc.sql("UPDATE execution_attempts SET lease_expires_at = now() - interval '1 second' WHERE execution_id = :e")
                .param("e", id).update();
        assertThat(maintenance.reapOnce()).isGreaterThanOrEqualTo(1);
        assertThat(statusOf(id)).isEqualTo("QUEUED");
        assertThat(jdbc.sql("SELECT status FROM execution_attempts WHERE execution_id = :e").param("e", id)
                .query(String.class).single()).isEqualTo("ABANDONED");
        internal(post(cb(id, 1, "heartbeat")).header(GRANT, g)).andExpect(status().isConflict());
        result(id, 1, g, "{\"status\":\"COMPLETED\",\"output\":" + OUTPUT + "}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("ATTEMPT_SUPERSEDED"));
        // Third lost worker exhausts max_attempts (3): FAILED WORKER_LOST.
        for (int n = 2; n <= 3; n++) {
            releaseDelayed(id);
            claim(id).andExpect(jsonPath("$.spec.attempt_no").value(n));
            jdbc.sql("UPDATE execution_attempts SET lease_expires_at = now() - interval '1 second' WHERE execution_id = :e AND status = 'RUNNING'")
                    .param("e", id).update();
            maintenance.reapOnce();
        }
        assertThat(statusOf(id)).isEqualTo("FAILED");
        assertThat(errorCode(id)).isEqualTo("WORKER_LOST");
    }

    @Test
    void sweeperEndsOverdueExecutionsAndReconcilerRepublishes() throws Exception {
        UUID late = startedAndQueued();
        jdbc.sql("UPDATE agent_executions SET deadline_at = now() - interval '1 second' WHERE id = :e").param("e", late).update();
        UUID waiting = startedAndQueued(conversation(owner, projectId, TestAgents.AGENT));
        result(waiting, 1, grant(claim(waiting).andReturn()),
                "{\"status\":\"WAITING_FOR_USER\",\"question\":{\"question\":\"Which crop?\"}}");
        jdbc.sql("UPDATE agent_executions SET wait_expires_at = now() - interval '1 second' WHERE id = :e")
                .param("e", waiting).update();
        UUID stuck = startedAndQueued(conversation(owner, projectId, TestAgents.AGENT));
        jdbc.sql("UPDATE agent_executions SET queued_at = now() - interval '16 minutes' WHERE id = :e")
                .param("e", stuck).update();

        maintenance.sweepOnce();
        assertThat(errorCode(late)).isEqualTo("DEADLINE_EXCEEDED");
        assertThat(errorCode(waiting)).isEqualTo("WAIT_EXPIRED");
        assertThat(errorCode(stuck)).isEqualTo("QUEUE_EXPIRED");
        assertThat(jdbc.sql("SELECT payload->>'code' FROM execution_events WHERE execution_id = :e AND event_type = 'execution.error'")
                .param("e", late).query(String.class).single()).isEqualTo("DEADLINE_EXCEEDED");

        SignedIn second = TestUsers.signUp(mvc, "reconcile");
        UUID p = project(second);
        TestAgents.document(jdbc, p, second.id(), "READY");
        UUID lost = id(start(second, p, conversation(second, p, TestAgents.AGENT), key(),
                input("How do the methods compare?", docOf(p))).andReturn(), "$.executionId");
        maintenance.relayOnce();
        jdbc.sql("UPDATE agent_executions SET queued_at = now() - interval '3 minutes' WHERE id = :e").param("e", lost).update();
        assertThat(maintenance.reconcileOnce()).isGreaterThanOrEqualTo(1);
        assertThat(count("SELECT count(*) FROM outbox_events WHERE aggregate_id = '" + lost + "' AND published_at IS NULL"))
                .isEqualTo(1);
    }

    // ---- security ---------------------------------------------------------------------------------------------

    @Test
    void internalRoutesAcceptOnlyTheRuntime() throws Exception {
        UUID id = startedAndQueued();
        mvc.perform(post("/internal/v1/executions/" + id + "/attempts").header("Authorization",
                        "Bearer " + ServiceTokens.ciPublisher()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workerId\":\"w\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(post("/internal/v1/executions/" + id + "/attempts").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"workerId\":\"w\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(owner.apply(post("/internal/v1/executions/" + id + "/attempts"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"workerId\":\"w\"}"))
                .andExpect(status().isUnauthorized());
        // A runtime token cannot publish the catalog, even if it claims the scope.
        String sneaky = ServiceTokens.mint("agent-runtime", "agent-runtime", "catalog:publish",
                ServiceTokens.AUDIENCE, java.time.Instant.now(), java.time.Duration.ofMinutes(1));
        mvc.perform(post("/internal/v1/admin/tool-manifests").header("Authorization", "Bearer " + sneaky)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"items\":[]}"))
                .andExpect(status().isForbidden());
        // A grant for one execution does not work for another.
        String g = grant(claim(id).andReturn());
        UUID other = startedAndQueued(conversation(owner, projectId, TestAgents.AGENT));
        claim(other);
        internal(post(cb(other, 1, "heartbeat")).header(GRANT, g)).andExpect(status().isForbidden());
    }

    @Test
    void knowledgeSearchIsScopedToTheGrantProjectAndTheExecutionsDocuments() throws Exception {
        UUID inScope = TestAgents.chunk(jdbc, projectId, doc,
                3, "Convolutional networks detected rice blast with 94 percent accuracy on field images.");
        UUID otherDoc = TestAgents.document(jdbc, projectId, owner.id(), "READY");
        TestAgents.chunk(jdbc, projectId, otherDoc, 1, "Rice blast detection with convolutional networks in labs.");
        SignedIn stranger = TestUsers.signUp(mvc, "stranger");
        UUID strangerProject = project(stranger);
        UUID strangerDoc = TestAgents.document(jdbc, strangerProject, stranger.id(), "READY");
        TestAgents.chunk(jdbc, strangerProject, strangerDoc, 1, "Rice blast convolutional networks field images.");

        UUID id = startedAndQueued();
        String g = grant(claim(id).andReturn());
        String search = "/internal/v1/executions/" + id + "/knowledge/search";
        String body = "{\"queries\":[\"How accurate is rice blast detection?\",\"convolutional networks\"],\"limit\":10}";
        MvcResult r = internal(post(search).header(GRANT, g).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk()).andReturn();
        List<String> ids = JsonPath.read(body(r), "$.passages[*].chunk_id");
        assertThat(ids).containsExactly(inScope.toString());   // only the execution's document, only this project
        mvc.perform(post(search).header("Authorization", RUNTIME).header(GRANT, g)
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(jsonPath("$.passages[0].document_id").value(doc.toString()))
                .andExpect(jsonPath("$.passages[0].page_start").value(3))
                .andExpect(jsonPath("$.passages[0].section").value("Results"))
                .andExpect(jsonPath("$.passages[0].title").value("paper.pdf"));
        // No grant, bad input, and a finished attempt are refused.
        internal(post(search).contentType(MediaType.APPLICATION_JSON).content(body)).andExpect(status().isForbidden());
        internal(post(search).header(GRANT, g).contentType(MediaType.APPLICATION_JSON).content("{\"queries\":[\" \"]}"))
                .andExpect(status().isBadRequest());
        result(id, 1, g, "{\"status\":\"FAILED\",\"errorClass\":\"INPUT\",\"errorCode\":\"X\"}");
        internal(post(search).header(GRANT, g).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isConflict());
    }

    @Test
    void sseRefusalsUseProblemJsonEvenForEventStreamClients() throws Exception {
        UUID id = startedAndQueued();
        SignedIn outsider = TestUsers.signUp(mvc, "sse-outsider");
        mvc.perform(outsider.apply(get("/api/v1/executions/" + id + "/events")).accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
        // Five open streams per user (rw.execution.max-streams-per-user); the sixth is refused.
        for (int i = 0; i < 5; i++) {
            mvc.perform(owner.apply(get("/api/v1/executions/" + id + "/events")).accept(MediaType.TEXT_EVENT_STREAM))
                    .andExpect(request().asyncStarted());
        }
        mvc.perform(owner.apply(get("/api/v1/executions/" + id + "/events")).accept(MediaType.TEXT_EVENT_STREAM))
                .andExpect(status().isTooManyRequests()).andExpect(jsonPath("$.code").value("TOO_MANY_STREAMS"));
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    static final String OUTPUT = "{\"summary\":\"Two papers compared.\",\"claims\":[],\"limitations\":[\"small sample\"],"
            + "\"matrix\":[]}";

    UUID startedAndQueued() throws Exception {
        return startedAndQueued(conversationId);
    }

    UUID startedAndQueued(UUID conversation) throws Exception {
        UUID id = id(start(owner, projectId, conversation, key(), input()).andExpect(status().isAccepted()).andReturn(),
                "$.executionId");
        maintenance.relayOnce();
        return id;
    }

    void releaseDelayed(UUID id) {
        jdbc.sql("UPDATE outbox_events SET available_at = now() WHERE aggregate_id = :e AND published_at IS NULL")
                .param("e", id).update();
        maintenance.relayOnce();
    }

    UUID docOf(UUID project) {
        return jdbc.sql("SELECT id FROM documents WHERE project_id = :p LIMIT 1").param("p", project)
                .query(UUID.class).single();
    }

    Map<String, Object> input() {
        return input("How do the methods in these papers compare?", doc);
    }

    Map<String, Object> input(String question) {
        return input(question, doc);
    }

    static Map<String, Object> input(String question, UUID document) {
        return Map.of("question", question, "document_ids", List.of(document.toString()));
    }

    ResultActions start(SignedIn user, UUID project, UUID conversation, String key, Map<String, Object> input)
            throws Exception {
        return mvc.perform(user.apply(post("/api/v1/projects/" + project + "/executions"))
                .header("Idempotency-Key", key).contentType(MediaType.APPLICATION_JSON)
                .content(startBody(conversation, input)));
    }

    String startBody(UUID conversation, Map<String, Object> input) throws Exception {
        return new tools.jackson.databind.json.JsonMapper().writeValueAsString(Map.of(
                "agentId", TestAgents.AGENT, "conversationId", conversation.toString(), "input", input));
    }

    ResultActions claim(UUID id) throws Exception {
        return internal(post("/internal/v1/executions/" + id + "/attempts").contentType(MediaType.APPLICATION_JSON)
                .content("{\"workerId\":\"worker-test\"}"));
    }

    ResultActions result(UUID id, int attempt, String grant, String body) throws Exception {
        return internal(post(cb(id, attempt, "result")).header(GRANT, grant).contentType(MediaType.APPLICATION_JSON)
                .content(body));
    }

    ResultActions internal(MockHttpServletRequestBuilder req) throws Exception {
        return mvc.perform(req.header("Authorization", RUNTIME));
    }

    static String cb(UUID id, int attempt, String what) {
        return "/internal/v1/executions/" + id + "/attempts/" + attempt + "/" + what;
    }

    static String grant(MvcResult claim) throws Exception {
        return JsonPath.read(claim.getResponse().getContentAsString(), "$.grantToken");
    }

    UUID project(SignedIn user) throws Exception {
        MvcResult r = mvc.perform(user.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"P " + UUID.randomUUID() + "\",\"researchTopic\":\"rice disease\"}"))
                .andExpect(status().isCreated()).andReturn();
        return id(r, "$.id");
    }

    UUID conversation(SignedIn user, UUID project, String agentId) throws Exception {
        MvcResult r = mvc.perform(user.apply(post("/api/v1/projects/" + project + "/conversations"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"agentId\":\"" + agentId + "\",\"title\":\"Method comparison\"}"))
                .andExpect(status().isCreated()).andReturn();
        return id(r, "$.id");
    }

    String statusOf(UUID id) {
        return jdbc.sql("SELECT status FROM agent_executions WHERE id = :e").param("e", id).query(String.class).single();
    }

    String errorCode(UUID id) {
        return jdbc.sql("SELECT error_code FROM agent_executions WHERE id = :e").param("e", id).query(String.class).single();
    }

    long count(String sql) {
        return jdbc.sql(sql).query(Long.class).single();
    }

    static UUID id(MvcResult r, String path) throws Exception {
        return UUID.fromString(JsonPath.read(r.getResponse().getContentAsString(), path));
    }

    static String body(MvcResult r) throws Exception {
        return r.getResponse().getContentAsString();
    }

    static String key() {
        return "key-" + UUID.randomUUID();
    }
}
