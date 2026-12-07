package ai.researchworkspace.common.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.domain.ErrorCodes;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class AuditEventTest {

    @Test
    void detailIsDefensivelyCopiedAndDefaultsToEmpty() {
        Map<String, Object> detail = new HashMap<>(Map.of("k", "v"));
        AuditEvent e = new AuditEvent(ActorType.USER, "u1", null, "login", "user", "u1", Outcome.ALLOWED, detail, null);
        detail.put("later", "change");
        assertThat(e.detail()).containsOnlyKeys("k");
        assertThat(new AuditEvent(ActorType.SYSTEM, "s", null, "a", "t", "1", Outcome.DENIED, null, null).detail())
                .isEmpty();
    }

    @Test
    void blankRequiredFieldsAreRejected() {
        assertThatThrownBy(() -> new AuditEvent(ActorType.USER, " ", null, "a", "t", "1", Outcome.ALLOWED, null, null))
                .isInstanceOf(IllegalArgumentException.class);
    }

    @Test
    void apiExceptionOnlyAcceptsErrorStatuses() {
        assertThatThrownBy(() -> new ApiException(200, "X", "no")).isInstanceOf(IllegalArgumentException.class);
        assertThat(ApiException.notFound("x").code()).isEqualTo(ErrorCodes.NOT_FOUND);
        assertThat(ErrorCodes.forStatus(429)).isEqualTo(ErrorCodes.RATE_LIMITED);
        assertThat(ErrorCodes.forStatus(502)).isEqualTo(ErrorCodes.INTERNAL);
    }
}
