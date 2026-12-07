package ai.researchworkspace.execution.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.CoreKeyProperties;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

/** Grant tokens (Ch.19.6): bound to execution and attempt, signed, expiring. */
class GrantTokensTest {
    static final Instant NOW = Instant.parse("2026-12-08T10:00:00Z");
    final GrantTokens grants = new GrantTokens(new CoreKeyProperties(null, null), Clock.fixed(NOW, ZoneOffset.UTC));
    final UUID exec = UUID.randomUUID();
    final UUID project = UUID.randomUUID();

    @Test
    void roundTrip() {
        String t = grants.issue(exec, 2, project, Map.of("knowledge_search", 10), NOW.plusSeconds(600));
        var g = grants.verify(t, exec, 2);
        assertThat(g.projectId()).isEqualTo(project);
        assertThat(g.tools()).containsEntry("knowledge_search", 10);
    }

    @Test
    void refusesOtherAttemptOtherExecutionExpiredForgedAndMissing() {
        String t = grants.issue(exec, 2, project, Map.of(), NOW.plusSeconds(600));
        assertCode(() -> grants.verify(t, exec, 1));
        assertCode(() -> grants.verify(t, UUID.randomUUID(), 2));
        assertCode(() -> grants.verify(null, exec, 2));
        assertCode(() -> grants.verify("not-a-jwt", exec, 2));
        String expired = grants.issue(exec, 2, project, Map.of(), NOW.minusSeconds(1));
        assertCode(() -> grants.verify(expired, exec, 2));
        var other = new GrantTokens(new CoreKeyProperties(null, null), Clock.fixed(NOW, ZoneOffset.UTC));
        String forged = other.issue(exec, 2, project, Map.of(), NOW.plusSeconds(600));
        assertCode(() -> grants.verify(forged, exec, 2));
    }

    private static void assertCode(org.assertj.core.api.ThrowableAssert.ThrowingCallable call) {
        assertThatThrownBy(call).isInstanceOf(ApiException.class)
                .satisfies(e -> assertThat(((ApiException) e).code()).isEqualTo("GRANT_INVALID"))
                .satisfies(e -> assertThat(((ApiException) e).status()).isEqualTo(403));
    }
}
