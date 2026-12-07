package ai.researchworkspace.auth.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.researchworkspace.testsupport.ServiceTokens;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;

/** Every way a service token can be wrong (blueprint Ch.19.6). */
class InternalJwtDecoderTest {
    static final InternalJwtDecoder DECODER = new InternalJwtDecoder(
            new InternalAuthProperties(Map.of("ci-publisher", ServiceTokens.publicKeyPem("ci-publisher"),
                    "agent-runtime", ""), null, null, null),
            Clock.systemUTC());

    static String token(String key, String issuer, String audience, Instant iat, Duration lifetime) {
        return ServiceTokens.mint(key, issuer, "catalog:publish", audience, iat, lifetime);
    }

    @Test
    void acceptsAValidToken() {
        Jwt jwt = DECODER.decode(ServiceTokens.ciPublisher());
        assertThat(jwt.getSubject()).isEqualTo("ci-publisher");
        assertThat(jwt.getClaimAsString("scope")).isEqualTo("catalog:publish");
        assertThat(jwt.getAudience()).containsExactly("core-internal");
    }

    @Test
    void rejectsForgedAndMisaddressedTokens() {
        Instant now = Instant.now();
        Duration min = Duration.ofMinutes(1);
        // Signed by a key that is not ci-publisher's.
        assertRejected(token("other-service", "ci-publisher", "core-internal", now, min), "bad signature");
        // An issuer the Core does not know.
        assertRejected(token("other-service", "other-service", "core-internal", now, min), "unknown issuer");
        // A configured but blank issuer is refused too.
        assertRejected(token("ci-publisher", "agent-runtime", "core-internal", now, min), "unknown issuer");
        // Meant for another service.
        assertRejected(token("ci-publisher", "ci-publisher", "agent-runtime", now, min), "wrong audience");
        // Algorithm confusion: HMAC tokens are never accepted.
        assertRejected(ServiceTokens.hs256("ci-publisher"), "ES256");
        assertRejected("not.a.jwt", "malformed");
    }

    @Test
    void rejectsStaleLongLivedAndFutureTokens() {
        Instant now = Instant.now();
        assertRejected(token("ci-publisher", "ci-publisher", "core-internal", now.minusSeconds(600),
                Duration.ofMinutes(2)), "expired");
        assertRejected(token("ci-publisher", "ci-publisher", "core-internal", now, Duration.ofMinutes(30)),
                "lifetime");
        assertRejected(token("ci-publisher", "ci-publisher", "core-internal", now.plusSeconds(300),
                Duration.ofMinutes(2)), "future");
    }

    private static void assertRejected(String token, String reason) {
        assertThatThrownBy(() -> DECODER.decode(token)).isInstanceOf(BadJwtException.class)
                .hasMessageContaining(reason);
    }
}
