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
            new Route(HttpMethod.DELETE, "/api/v1/projects/{projectId}/notes/{noteId}", null));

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

    @BeforeEach
    void setUp() throws Exception {
        owner = TestUsers.signUp(mvc, "owner");
        outsider = TestUsers.signUp(mvc, "outsider");
        projectId = create(owner, "Victim project");
        MvcResult note = mvc.perform(owner.apply(post("/api/v1/projects/" + projectId + "/notes"))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"Secret\",\"body\":\"canary-7f3a\"}"))
                .andExpect(status().isCreated()).andReturn();
        noteId = JsonPath.read(note.getResponse().getContentAsString(), "$.noteId");
    }

    String create(SignedIn user, String name) throws Exception {
        MvcResult r = mvc.perform(user.apply(post("/api/v1/projects")).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"" + name + "\",\"researchTopic\":\"rice\"}"))
                .andExpect(status().isCreated()).andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.id");
    }

    String fill(String template) {
        return template.replace("{projectId}", projectId).replace("{noteId}", noteId);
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
            var req = outsider.apply(request(route.method(), fill(route.path())));
            if (route.body() != null) {
                req = req.contentType(MediaType.APPLICATION_JSON).content(route.body());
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
