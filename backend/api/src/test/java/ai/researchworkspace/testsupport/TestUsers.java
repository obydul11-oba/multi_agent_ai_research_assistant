package ai.researchworkspace.testsupport;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** Registers and signs in users through the real auth endpoints, for integration tests. */
public final class TestUsers {
    public static final String PASSWORD = "correct horse battery staple";

    /** A signed-in browser: session cookie plus CSRF token. */
    public record SignedIn(UUID id, String email, Cookie cookie, String csrf) {
        /** Adds the session cookie, and the CSRF header for state-changing methods. */
        public MockHttpServletRequestBuilder apply(MockHttpServletRequestBuilder request) {
            return request.cookie(cookie).header("X-CSRF-Token", csrf);
        }
    }

    public static SignedIn signUp(MockMvc mvc, String label) throws Exception {
        String email = label + "-" + UUID.randomUUID() + "@example.org";
        MvcResult reg = mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\",\"displayName\":\"%s\"}"
                                .formatted(email, PASSWORD, label)))
                .andExpect(status().isCreated()).andReturn();
        UUID id = UUID.fromString(JsonPath.read(reg.getResponse().getContentAsString(), "$.id"));
        MvcResult login = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        return new SignedIn(id, email, login.getResponse().getCookie("rw_session"),
                JsonPath.read(login.getResponse().getContentAsString(), "$.csrfToken"));
    }

    private TestUsers() {}
}
