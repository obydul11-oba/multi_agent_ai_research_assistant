package ai.researchworkspace.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.common.domain.Trace;
import ai.researchworkspace.db.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** U21 (Ch.26.1, Ch.26.3, Ch.19.8): health groups, metrics, trace context on responses, audit rows and commands. */
@IntegrationTest
class OperationsIntegrationTest {
    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;

    @Test
    void livenessAndReadinessAreSeparateGroups() throws Exception {
        mvc.perform(get("/actuator/health/liveness")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/actuator/health/readiness")).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("UP"));
        // No details leak to anonymous callers.
        mvc.perform(get("/actuator/health")).andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    void probesAreAlsoOnTheMainPortForPlatformHealthChecks() throws Exception {
        mvc.perform(get("/livez")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"));
        mvc.perform(get("/readyz")).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("UP"))
                .andExpect(jsonPath("$.components").doesNotExist());
    }

    @Test
    void prometheusMetricsIncludeRequestHistograms() throws Exception {
        mvc.perform(get("/actuator/health/liveness"));
        String body = mvc.perform(get("/actuator/prometheus")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
        assertThat(body).contains("http_server_requests_seconds_bucket").contains("application=\"research-workspace-api\"");
    }

    @Test
    void everyResponseCarriesATraceIdAndAnIncomingTraceIsContinued() throws Exception {
        String started = mvc.perform(get("/actuator/health/liveness")).andReturn().getResponse()
                .getHeader(TraceFilter.RESPONSE_HEADER);
        assertThat(started).matches("[0-9a-f]{32}");

        String traceId = "4bf92f3577b34da6a3ce929d0e0e4736";
        String email = "t-" + UUID.randomUUID() + "@example.org";
        MvcResult r = mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .header("traceparent", "00-" + traceId + "-00f067aa0ba902b7-01")
                        .content("{\"email\":\"%s\",\"password\":\"correct horse battery staple\",\"displayName\":\"T\"}"
                                .formatted(email)))
                .andExpect(status().isCreated()).andReturn();
        assertThat(r.getResponse().getHeader(TraceFilter.RESPONSE_HEADER)).isEqualTo(traceId);
        String id = JsonPath.read(r.getResponse().getContentAsString(), "$.id");
        assertThat(jdbc.sql("SELECT trace_id FROM audit_log WHERE action = 'auth.register' AND actor_id = :u")
                .param("u", id).query(String.class).single()).isEqualTo(traceId);
    }

    @Test
    void malformedTraceparentStartsANewTrace() {
        assertThat(Trace.continueOrStart("00-" + "0".repeat(32) + "-00f067aa0ba902b7-01")).doesNotContain("0".repeat(32));
        assertThat(Trace.continueOrStart("garbage")).matches("00-[0-9a-f]{32}-[0-9a-f]{16}-01");
        String kept = Trace.continueOrStart("00-4bf92f3577b34da6a3ce929d0e0e4736-00f067aa0ba902b7-01");
        assertThat(Trace.traceIdOf(kept)).isEqualTo("4bf92f3577b34da6a3ce929d0e0e4736");
        assertThat(kept).doesNotContain("00f067aa0ba902b7");   // a new span
    }
}
