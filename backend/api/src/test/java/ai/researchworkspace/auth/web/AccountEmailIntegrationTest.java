package ai.researchworkspace.auth.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import ai.researchworkspace.auth.service.AccountEmailService;
import ai.researchworkspace.db.IntegrationTest;
import ai.researchworkspace.testsupport.RecordingMailer;
import com.jayway.jsonpath.JsonPath;
import jakarta.servlet.http.Cookie;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;

/** U21 (Ch.25.1, Ch.27.1 step 1): email verification and password reset with single-use tokens. */
@IntegrationTest
class AccountEmailIntegrationTest {
    static final String PASSWORD = "correct horse battery staple";
    static final String NEW_PASSWORD = "a different long passphrase";

    @Autowired MockMvc mvc;
    @Autowired JdbcClient jdbc;
    @Autowired RecordingMailer mail;
    @Autowired AccountEmailService emails;

    static MockHttpServletRequestBuilder json(String path, String body) {
        return post(path).contentType(MediaType.APPLICATION_JSON).content(body);
    }

    String register(String email) throws Exception {
        MvcResult r = mvc.perform(json("/api/v1/auth/register",
                        "{\"email\":\"%s\",\"password\":\"%s\",\"displayName\":\"Rima\"}".formatted(email, PASSWORD)))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.emailVerified").value(false))
                .andExpect(jsonPath("$.verificationRequired").value(false))
                .andReturn();
        return JsonPath.read(r.getResponse().getContentAsString(), "$.id");
    }

    Cookie login(String email, String password) throws Exception {
        return mvc.perform(json("/api/v1/auth/login", "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, password)))
                .andExpect(status().isOk()).andReturn().getResponse().getCookie("rw_session");
    }

    @Test
    void registrationSendsASingleUseVerificationLink() throws Exception {
        String email = "v-" + UUID.randomUUID() + "@example.org";
        String id = register(email);
        String token = mail.lastToken(email, "/verify-email?token=").orElseThrow();
        assertThat(mail.to(email).getFirst().body()).contains("http://localhost:3000/verify-email?token=" + token);
        // Only the hash is stored.
        assertThat(jdbc.sql("SELECT count(*) FROM auth_tokens WHERE token_hash = :t").param("t", token)
                .query(Long.class).single()).isZero();

        Cookie session = login(email, PASSWORD);
        mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(jsonPath("$.emailVerified").value(false));

        mvc.perform(json("/api/v1/auth/verify-email", "{\"token\":\"" + token + "\"}")).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/auth/me").cookie(session)).andExpect(jsonPath("$.emailVerified").value(true));
        mvc.perform(json("/api/v1/auth/verify-email", "{\"token\":\"" + token + "\"}"))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TOKEN_INVALID"));
        assertThat(jdbc.sql("SELECT count(*) FROM audit_log WHERE action = 'auth.email_verified' AND actor_id = :u")
                .param("u", id).query(Long.class).single()).isEqualTo(1);

        // Verified accounts get no further links.
        int before = mail.to(email).size();
        mvc.perform(json("/api/v1/auth/verify-email/resend", "{\"email\":\"" + email + "\"}"))
                .andExpect(status().isAccepted());
        assertThat(mail.to(email)).hasSize(before);
    }

    @Test
    void aNewVerificationLinkVoidsTheOldOne() throws Exception {
        String email = "v2-" + UUID.randomUUID() + "@example.org";
        register(email);
        String first = mail.lastToken(email, "/verify-email").orElseThrow();
        mvc.perform(json("/api/v1/auth/verify-email/resend", "{\"email\":\"" + email + "\"}"))
                .andExpect(status().isAccepted());
        String second = mail.lastToken(email, "/verify-email").orElseThrow();
        assertThat(second).isNotEqualTo(first);
        mvc.perform(json("/api/v1/auth/verify-email", "{\"token\":\"" + first + "\"}")).andExpect(status().isBadRequest());
        mvc.perform(json("/api/v1/auth/verify-email", "{\"token\":\"" + second + "\"}")).andExpect(status().isNoContent());
    }

    @Test
    void passwordResetSetsTheNewPasswordAndEndsEverySession() throws Exception {
        String email = "p-" + UUID.randomUUID() + "@example.org";
        register(email);
        Cookie old = login(email, PASSWORD);

        mvc.perform(json("/api/v1/auth/password-reset", "{\"email\":\"" + email.toUpperCase() + "\"}"))
                .andExpect(status().isAccepted());
        String token = mail.lastToken(email, "/reset-password?token=").orElseThrow();

        // A weak password is refused without using the token.
        mvc.perform(json("/api/v1/auth/password-reset/confirm",
                        "{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, email.split("@")[0] + "!!")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("VALIDATION_FAILED"));
        mvc.perform(json("/api/v1/auth/password-reset/confirm",
                        "{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, NEW_PASSWORD)))
                .andExpect(status().isNoContent());

        mvc.perform(get("/api/v1/auth/me").cookie(old)).andExpect(status().isUnauthorized());
        mvc.perform(json("/api/v1/auth/login", "{\"email\":\"%s\",\"password\":\"%s\"}".formatted(email, PASSWORD)))
                .andExpect(status().isUnauthorized());
        Cookie fresh = login(email, NEW_PASSWORD);
        // The link proved access to the mailbox.
        mvc.perform(get("/api/v1/auth/me").cookie(fresh)).andExpect(jsonPath("$.emailVerified").value(true));

        mvc.perform(json("/api/v1/auth/password-reset/confirm",
                        "{\"token\":\"%s\",\"newPassword\":\"%s\"}".formatted(token, "yet another long passphrase")))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TOKEN_INVALID"));
    }

    @Test
    void anUnknownAddressGetsTheSameAnswerAndNoMail() throws Exception {
        String email = "nobody-" + UUID.randomUUID() + "@example.org";
        mvc.perform(json("/api/v1/auth/password-reset", "{\"email\":\"" + email + "\"}")).andExpect(status().isAccepted());
        mvc.perform(json("/api/v1/auth/verify-email/resend", "{\"email\":\"" + email + "\"}"))
                .andExpect(status().isAccepted());
        assertThat(mail.to(email)).isEmpty();
        mvc.perform(json("/api/v1/auth/password-reset/confirm",
                        "{\"token\":\"made-up\",\"newPassword\":\"%s\"}".formatted(NEW_PASSWORD)))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("TOKEN_INVALID"));
    }

    @Test
    void resetRequestsAreLimitedPerAddress() throws Exception {
        String email = "rl-" + UUID.randomUUID() + "@example.org";
        register(email);
        for (int i = 0; i < 3; i++) {
            mvc.perform(json("/api/v1/auth/password-reset", "{\"email\":\"" + email + "\"}"))
                    .andExpect(status().isAccepted());
        }
        mvc.perform(json("/api/v1/auth/password-reset", "{\"email\":\"" + email + "\"}"))
                .andExpect(status().isTooManyRequests());
    }

    @Test
    void expiredTokensAreRemovedByRetention() {
        jdbc.sql("""
                INSERT INTO auth_tokens (user_id, purpose, token_hash, expires_at)
                SELECT id, 'RESET_PASSWORD', repeat('e', 64), now() - interval '3 days' FROM users LIMIT 1
                """).update();
        assertThat(emails.deleteExpiredTokens()).isGreaterThanOrEqualTo(1);
        assertThat(jdbc.sql("SELECT count(*) FROM auth_tokens WHERE token_hash = repeat('e', 64)")
                .query(Long.class).single()).isZero();
    }
}
