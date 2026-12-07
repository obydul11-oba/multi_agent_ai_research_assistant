package ai.researchworkspace.auth.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.db.IntegrationTest;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;

/** U02 end to end: PostgreSQL users, Argon2id, Spring Session in Redis, cookie attributes, CSRF, disable. */
@IntegrationTest
class AuthIntegrationTest {
    static final String PASSWORD = "correct horse battery staple";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired StringRedisTemplate redis;

    String register(String email) throws Exception {
        MvcResult r = mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\",\"displayName\":\"Rima\"}".formatted(email, PASSWORD)))
                .andExpect(status().isCreated()).andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.id");
    }

    @Test
    void fullSessionLifecycle() throws Exception {
        String email = "r-" + UUID.randomUUID() + "@example.org";
        String id = register(email);

        assertThat(jdbc.sql("SELECT password_hash FROM users WHERE id = :id").param("id", UUID.fromString(id))
                .query(String.class).single()).startsWith("$argon2id$");

        // Registering the same address with different case is a conflict (citext).
        mvc.perform(post("/api/v1/auth/register").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\",\"displayName\":\"Rima\"}"
                                .formatted(email.toUpperCase(), PASSWORD)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("EMAIL_TAKEN"));

        MvcResult login = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)))
                .andExpect(status().isOk()).andReturn();
        Cookie cookie = login.getResponse().getCookie("rw_session");
        assertThat(cookie).isNotNull();
        assertThat(cookie.isHttpOnly()).isTrue();
        assertThat(cookie.getSecure()).isTrue();
        assertThat(login.getResponse().getHeader("Set-Cookie")).contains("SameSite=Lax");
        String csrf = JsonPath.read(login.getResponse().getContentAsString(), "$.csrfToken");

        // The session is stored server-side in Redis under the rw:session namespace.
        assertThat(redis.keys("rw:session:*")).isNotEmpty();

        mvc.perform(get("/api/v1/auth/me").cookie(cookie))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(id))
                .andExpect(jsonPath("$.csrfToken").value(csrf));

        mvc.perform(patch("/api/v1/auth/me").cookie(cookie).header("X-CSRF-Token", csrf)
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"Rima H\",\"preferences\":{\"citationStyle\":\"ieee\"}}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.displayName").value("Rima H"))
                .andExpect(jsonPath("$.preferences.citationStyle").value("ieee"));

        mvc.perform(post("/api/v1/auth/logout").cookie(cookie).header("X-CSRF-Token", csrf))
                .andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/auth/me").cookie(cookie)).andExpect(status().isUnauthorized());

        assertThat(jdbc.sql("SELECT action FROM audit_log WHERE actor_id = :id ORDER BY id")
                .param("id", id).query(String.class).list())
                .containsExactly("auth.register", "auth.login", "auth.logout");
    }

    @Test
    void disablingAnAccountRevokesItsLiveSession() throws Exception {
        String email = "d-" + UUID.randomUUID() + "@example.org";
        String id = register(email);
        Cookie cookie = mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("rw_session");
        mvc.perform(get("/api/v1/auth/me").cookie(cookie)).andExpect(status().isOk());

        jdbc.sql("UPDATE users SET status = 'DISABLED' WHERE id = :id").param("id", UUID.fromString(id)).update();

        mvc.perform(get("/api/v1/auth/me").cookie(cookie)).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/v1/auth/login").contentType(MediaType.APPLICATION_JSON)
                        .content("{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("BAD_CREDENTIALS"));
    }
}
