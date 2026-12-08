package ai.researchworkspace.auth.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.auth.service.AuthService;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.RateLimitedException;
import ai.researchworkspace.user.domain.User;
import ai.researchworkspace.user.domain.User.PlatformRole;
import ai.researchworkspace.user.domain.User.UserStatus;
import ai.researchworkspace.user.service.UserService;
import com.jayway.jsonpath.JsonPath;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.mock.web.MockHttpSession;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** Security behaviour of /api/v1/auth over the real filter chain, with services mocked (no Redis or DB). */
@WebMvcTest(AuthController.class)
@Import(SecurityConfig.class)
class AuthWebTest {
    static final UUID ID = UUID.fromString("8a1c0000-0000-0000-0000-000000000001");
    static final AuthenticatedUser PRINCIPAL = new AuthenticatedUser(ID, "r@example.org", "Rima", "USER");
    static final String LOGIN = "{\"email\":\"r@example.org\",\"password\":\"correct horse battery staple\"}";

    @Autowired MockMvc mvc;
    @MockitoBean AuthService auth;
    @MockitoBean UserService users;
    @MockitoBean ai.researchworkspace.auth.service.AccountEmailService emails;

    static User user(Map<String, Object> prefs) {
        return new User(ID, "r@example.org", "hash", "Rima", PlatformRole.USER, UserStatus.ACTIVE, prefs,
                Instant.now(), Instant.now(), Instant.now());
    }

    @BeforeEach
    void setUp() {
        when(auth.login(eq("r@example.org"), anyString(), anyString())).thenReturn(PRINCIPAL);
        when(users.sessionAllowed(eq(ID), any())).thenReturn(true);
        when(users.get(ID)).thenReturn(user(Map.of("citationStyle", "apa")));
    }

    record Session(MockHttpSession session, String csrf) {}

    Session login() throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(ID.toString()))
                .andExpect(jsonPath("$.displayName").value("Rima"))
                .andExpect(jsonPath("$.csrfToken").isNotEmpty())
                .andReturn();
        return new Session((MockHttpSession) r.getRequest().getSession(false),
                JsonPath.read(r.getResponse().getContentAsString(), "$.csrfToken"));
    }

    @Test
    void registerNeedsNoSessionOrCsrfAndReturns201() throws Exception {
        when(auth.register(eq("r@example.org"), anyString(), eq("Rima"), anyString())).thenReturn(user(Map.of()));
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"r@example.org\",\"password\":\"correct horse battery staple\",\"displayName\":\"Rima\"}"))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(ID.toString()))
                .andExpect(jsonPath("$.email").value("r@example.org"))
                .andExpect(jsonPath("$.displayName").value("Rima"))
                .andExpect(jsonPath("$.password").doesNotExist())
                .andExpect(jsonPath("$.passwordHash").doesNotExist());
    }

    @Test
    void registerValidatesInput() throws Exception {
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"not-an-email\",\"password\":\"short\",\"displayName\":\"\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("VALIDATION_FAILED"))
                .andExpect(jsonPath("$.errors.length()").value(3));
    }

    @Test
    void badCredentialsAre401ProblemJson() throws Exception {
        when(auth.login(eq("x@example.org"), anyString(), anyString()))
                .thenThrow(new ApiException(401, "BAD_CREDENTIALS", "Email or password is incorrect"));
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"x@example.org\",\"password\":\"whatever-it-is\"}"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
    }

    @Test
    void rateLimitedLoginIs429WithRetryAfter() throws Exception {
        when(auth.login(eq("x@example.org"), anyString(), anyString()))
                .thenThrow(new RateLimitedException("Too many failed logins for this account", 120));
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"x@example.org\",\"password\":\"whatever-it-is\"}"))
                .andExpect(status().isTooManyRequests())
                .andExpect(header().string("Retry-After", "120"))
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"));
    }

    @Test
    void meWithoutSessionIs401ProblemJson() throws Exception {
        mvc.perform(get("/api/v1/auth/me"))
                .andExpect(status().isUnauthorized())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_PROBLEM_JSON))
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"))
                .andExpect(jsonPath("$.type").value("urn:rw:error:UNAUTHENTICATED"));
    }

    @Test
    void loginRotatesTheSessionIdAndMeWorks() throws Exception {
        MockHttpSession before = new MockHttpSession();
        String oldId = before.getId();
        MvcResult r = mvc.perform(post("/api/v1/auth/login").session(before)
                        .contentType(MediaType.APPLICATION_JSON).content(LOGIN))
                .andExpect(status().isOk()).andReturn();
        assertThat(r.getRequest().getSession(false).getId()).isNotEqualTo(oldId);

        Session s = new Session((MockHttpSession) r.getRequest().getSession(false),
                JsonPath.read(r.getResponse().getContentAsString(), "$.csrfToken"));
        mvc.perform(get("/api/v1/auth/me").session(s.session()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(ID.toString()))
                .andExpect(jsonPath("$.email").value("r@example.org"))
                .andExpect(jsonPath("$.platformRole").value("USER"))
                .andExpect(jsonPath("$.preferences.citationStyle").value("apa"))
                .andExpect(jsonPath("$.csrfToken").value(s.csrf()));
    }

    @Test
    void stateChangingCallsNeedTheCsrfHeader() throws Exception {
        Session s = login();
        String body = "{\"preferences\":{\"citationStyle\":\"ieee\"}}";
        mvc.perform(patch("/api/v1/auth/me").session(s.session()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));
        mvc.perform(patch("/api/v1/auth/me").session(s.session()).header("X-CSRF-Token", "forged")
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("CSRF_INVALID"));

        when(users.updateProfile(eq(ID), any(), any())).thenReturn(user(Map.of("citationStyle", "ieee")));
        mvc.perform(patch("/api/v1/auth/me").session(s.session()).header("X-CSRF-Token", s.csrf())
                        .contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.preferences.citationStyle").value("ieee"));
        verify(users).updateProfile(eq(ID), eq(null), eq(Map.of("citationStyle", "ieee")));
    }

    @Test
    void unauthenticatedPostWithoutCsrfIs401Not403() throws Exception {
        mvc.perform(post("/api/v1/auth/logout"))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
    }

    @Test
    void logoutEndsTheSession() throws Exception {
        Session s = login();
        mvc.perform(post("/api/v1/auth/logout").session(s.session()).header("X-CSRF-Token", s.csrf()))
                .andExpect(status().isNoContent());
        assertThat(s.session().isInvalid()).isTrue();
        verify(auth).recordLogout(PRINCIPAL);
        mvc.perform(get("/api/v1/auth/me").session(new MockHttpSession()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void disablingTheAccountEndsTheSessionImmediately() throws Exception {
        Session s = login();
        when(users.sessionAllowed(eq(ID), any())).thenReturn(false);
        mvc.perform(get("/api/v1/auth/me").session(s.session()))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("UNAUTHENTICATED"));
        assertThat(s.session().isInvalid()).isTrue();
    }

    @Test
    void sessionsExpireSevenDaysAfterLogin() throws Exception {
        Session s = login();
        s.session().setAttribute(SessionManager.LOGIN_AT, Instant.now().minus(SessionManager.ABSOLUTE_TIMEOUT).minusSeconds(1));
        mvc.perform(get("/api/v1/auth/me").session(s.session()))
                .andExpect(status().isUnauthorized());
    }

    @Test
    void securityHeadersArePresent() throws Exception {
        mvc.perform(get("/api/v1/auth/me"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(header().string("X-Frame-Options", "DENY"))
                .andExpect(header().string("Content-Security-Policy", "default-src 'none'; frame-ancestors 'none'"))
                .andExpect(header().string("Referrer-Policy", "no-referrer"));
    }

    @Test
    void unknownRoutesAreDeniedByDefault() throws Exception {
        mvc.perform(get("/api/v1/anything")).andExpect(status().isUnauthorized());
    }
}
