package ai.researchworkspace.project.web;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.csrf;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.auth.web.SecurityConfig;
import ai.researchworkspace.auth.web.SessionManager;
import org.springframework.mock.web.MockHttpSession;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.project.domain.Note;
import ai.researchworkspace.project.domain.Project;
import ai.researchworkspace.project.domain.ProjectCounts;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.NoteService;
import ai.researchworkspace.project.service.ProjectService;
import ai.researchworkspace.project.service.ProjectService.ProjectDetails;
import ai.researchworkspace.project.service.ProjectService.ProjectPatch;
import ai.researchworkspace.user.service.UserService;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.RequestPostProcessor;

/** HTTP contract of /api/v1/projects and notes (Ch.20.4, 20.11) over the real security chain; services mocked. */
@WebMvcTest({ProjectController.class, NoteController.class})
@Import(SecurityConfig.class)
class ProjectWebTest {
    static final UUID USER = UUID.fromString("8a1c0000-0000-0000-0000-000000000001");
    static final UUID PID = UUID.fromString("3f1a0000-0000-0000-0000-000000000001");
    static final Instant T = Instant.parse("2026-12-04T09:00:00Z");
    static final Project PROJECT = new Project(PID, USER, "Rice disease detection",
            "Deep learning for rice leaf disease detection", "Computer vision", null, Project.Status.ACTIVE, 0, T, T,
            ProjectRole.OWNER);

    @Autowired MockMvc mvc;
    @MockitoBean ProjectService projects;
    @MockitoBean NoteService notes;
    @MockitoBean UserService users;

    /** A signed-in user with a real session carrying the login time, as SessionManager.establish leaves it. */
    static RequestPostProcessor signedIn() {
        var principal = new AuthenticatedUser(USER, "r@example.org", "Rima", "USER");
        RequestPostProcessor auth = authentication(UsernamePasswordAuthenticationToken.authenticated(principal, null,
                List.of(new SimpleGrantedAuthority("ROLE_USER"))));
        return request -> {
            MockHttpSession session = new MockHttpSession();
            session.setAttribute(SessionManager.LOGIN_AT, Instant.now());
            request.setSession(session);
            return auth.postProcessRequest(request);
        };
    }

    @BeforeEach
    void setUp() {
        when(users.sessionAllowed(eq(USER), any())).thenReturn(true);
    }

    @Test
    void createReturns201WithLocationAndEtag() throws Exception {
        when(projects.create(USER, "Rice disease detection", "Deep learning for rice leaf disease detection",
                "Computer vision", null)).thenReturn(PROJECT);
        mvc.perform(post("/api/v1/projects").with(signedIn()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"name":"Rice disease detection","researchTopic":"Deep learning for rice leaf disease detection",
                                 "researchDomain":"Computer vision"}"""))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/projects/" + PID))
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.id").value(PID.toString()))
                .andExpect(jsonPath("$.status").value("ACTIVE"))
                .andExpect(jsonPath("$.role").value("OWNER"))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.createdAt").value("2026-12-04T09:00:00Z"))
                .andExpect(jsonPath("$.counts").doesNotExist());
    }

    @Test
    void createValidatesNameAndTopicLength() throws Exception {
        mvc.perform(post("/api/v1/projects").with(signedIn()).with(csrf()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"\",\"researchTopic\":\"" + "x".repeat(2001) + "\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors.length()").value(2));
        verifyNoInteractions(projects);
    }

    @Test
    void writesNeedCsrfAndASession() throws Exception {
        mvc.perform(post("/api/v1/projects").contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/projects").with(signedIn()).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"name\":\"x\"}"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("CSRF_INVALID"));
    }

    @Test
    void getIncludesCountsAndEtag() throws Exception {
        when(projects.get(USER, PID)).thenReturn(new ProjectDetails(PROJECT, new ProjectCounts(8, 0, 8, 1)));
        mvc.perform(get("/api/v1/projects/" + PID).with(signedIn()))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"0\""))
                .andExpect(jsonPath("$.counts.documents").value(8))
                .andExpect(jsonPath("$.counts.approvedFindings").value(0));
    }

    @Test
    void notFoundFromTheGuardIsProblemJson() throws Exception {
        when(projects.get(USER, PID)).thenThrow(ApiException.notFound("Project not found"));
        mvc.perform(get("/api/v1/projects/" + PID).with(signedIn()))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("NOT_FOUND"));
    }

    @Test
    void invalidUuidIs400() throws Exception {
        mvc.perform(get("/api/v1/projects/not-a-uuid").with(signedIn()))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
    }

    @Test
    void listPassesFiltersAndReturnsPageShape() throws Exception {
        when(projects.list(USER, Project.Status.ARCHIVED, "abc", 5)).thenReturn(new Page<>(List.of(PROJECT), "next"));
        mvc.perform(get("/api/v1/projects?status=ARCHIVED&cursor=abc&limit=5").with(signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].id").value(PID.toString()))
                .andExpect(jsonPath("$.nextCursor").value("next"));
        mvc.perform(get("/api/v1/projects?status=NONSENSE").with(signedIn()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void patchWithoutIfMatchPassesNullSoTheServiceAuthorisesFirst() throws Exception {
        when(projects.update(eq(USER), eq(PID), isNull(), any()))
                .thenThrow(new ApiException(428, "PRECONDITION_REQUIRED", "If-Match required"));
        mvc.perform(patch("/api/v1/projects/" + PID).with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"researchTopic\":\"Field images\"}"))
                .andExpect(status().isPreconditionRequired())
                .andExpect(jsonPath("$.code").value("PRECONDITION_REQUIRED"));
        verify(projects).update(eq(USER), eq(PID), isNull(), any());
    }

    @Test
    void malformedIfMatchIs400() throws Exception {
        mvc.perform(patch("/api/v1/projects/" + PID).with(signedIn()).with(csrf()).header("If-Match", "\"abc\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isBadRequest());
        verifyNoInteractions(projects);
    }

    @Test
    void patchPassesVersionAndReturnsNewEtag() throws Exception {
        Project updated = new Project(PID, USER, PROJECT.name(), "Field images", "Computer vision", null,
                Project.Status.ACTIVE, 1, T, T, ProjectRole.OWNER);
        when(projects.update(eq(USER), eq(PID), eq(0L), any(ProjectPatch.class))).thenReturn(updated);
        mvc.perform(patch("/api/v1/projects/" + PID).with(signedIn()).with(csrf()).header("If-Match", "\"0\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"researchTopic\":\"Field images\"}"))
                .andExpect(status().isOk())
                .andExpect(header().string("ETag", "\"1\""))
                .andExpect(jsonPath("$.researchTopic").value("Field images"))
                .andExpect(jsonPath("$.version").value(1));
        verify(projects).update(USER, PID, 0L, new ProjectPatch(null, "Field images", null, null));
    }

    @Test
    void staleVersionIs412() throws Exception {
        when(projects.update(eq(USER), eq(PID), anyLong(), any()))
                .thenThrow(new ApiException(412, "VERSION_CONFLICT", "changed"));
        mvc.perform(patch("/api/v1/projects/" + PID).with(signedIn()).with(csrf()).header("If-Match", "\"3\"")
                        .contentType(MediaType.APPLICATION_JSON).content("{\"name\":\"x\"}"))
                .andExpect(status().isPreconditionFailed())
                .andExpect(jsonPath("$.code").value("VERSION_CONFLICT"));
    }

    @Test
    void archiveAndDelete() throws Exception {
        Project archived = new Project(PID, USER, PROJECT.name(), null, null, null, Project.Status.ARCHIVED, 1, T, T,
                ProjectRole.OWNER);
        when(projects.archive(USER, PID)).thenReturn(archived);
        mvc.perform(post("/api/v1/projects/" + PID + "/archive").with(signedIn()).with(csrf()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(PID.toString()))
                .andExpect(jsonPath("$.status").value("ARCHIVED"));

        when(projects.delete(USER, PID, "Rice disease detection")).thenReturn(new ProjectService.Deletion(
                Project.Status.PENDING_DELETION, Instant.parse("2027-01-03T09:00:00Z")));
        mvc.perform(delete("/api/v1/projects/" + PID).with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"confirmName\":\"Rice disease detection\"}"))
                .andExpect(status().isAccepted())
                .andExpect(jsonPath("$.status").value("PENDING_DELETION"))
                .andExpect(jsonPath("$.purgeAfter").value("2027-01-03T09:00:00Z"));

        mvc.perform(delete("/api/v1/projects/" + PID).with(signedIn()).with(csrf()))
                .andExpect(status().isBadRequest());
    }

    @Test
    void noteLifecycleShapes() throws Exception {
        UUID nid = UUID.fromString("40000000-0000-0000-0000-00000000000a");
        Note note = new Note(nid, PID, USER, "Scope", "Rice only.", true, null, T, T);
        when(notes.create(USER, PID, "Scope", "Rice only.", true, null)).thenReturn(note);
        mvc.perform(post("/api/v1/projects/" + PID + "/notes").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"title\":\"Scope\",\"body\":\"Rice only.\",\"visibleToAgents\":true}"))
                .andExpect(status().isCreated())
                .andExpect(header().string("Location", "/api/v1/projects/" + PID + "/notes/" + nid))
                .andExpect(jsonPath("$.noteId").value(nid.toString()))
                .andExpect(jsonPath("$.visibleToAgents").value(true));

        when(notes.list(eq(USER), eq(PID), isNull(), isNull())).thenReturn(new Page<>(List.of(note), null));
        mvc.perform(get("/api/v1/projects/" + PID + "/notes").with(signedIn()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[0].title").value("Scope"))
                .andExpect(jsonPath("$.nextCursor").doesNotExist());

        mvc.perform(delete("/api/v1/projects/" + PID + "/notes/" + nid).with(signedIn()).with(csrf()))
                .andExpect(status().isNoContent());
        verify(notes).delete(USER, PID, nid);

        mvc.perform(post("/api/v1/projects/" + PID + "/notes").with(signedIn()).with(csrf())
                        .contentType(MediaType.APPLICATION_JSON).content("{\"title\":\"x\",\"body\":\"" + "b".repeat(20001) + "\"}"))
                .andExpect(status().isBadRequest());
    }
}
