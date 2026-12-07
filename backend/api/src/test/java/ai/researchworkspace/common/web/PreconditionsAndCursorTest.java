package ai.researchworkspace.common.web;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.Cursor;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class PreconditionsAndCursorTest {

    @Test
    void ifMatchForms() {
        assertThat(Preconditions.requiredVersion("\"3\"")).isEqualTo(3);
        assertThat(Preconditions.requiredVersion("W/\"4\"")).isEqualTo(4);
        assertThat(Preconditions.requiredVersion(" 5 ")).isEqualTo(5);
        assertThat(Preconditions.etag(6)).isEqualTo("\"6\"");
    }

    @Test
    void missingIfMatchIs428AndGarbageIs400() {
        assertThatThrownBy(() -> Preconditions.requiredVersion(null))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(428);
                    assertThat(e.code()).isEqualTo("PRECONDITION_REQUIRED");
                });
        assertThatThrownBy(() -> Preconditions.requiredVersion("\"abc\""))
                .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(400));
        assertThatThrownBy(() -> Preconditions.requiredVersion("-1")).isInstanceOf(ApiException.class);
    }

    @Test
    void cursorRoundTripsAtMicrosecondPrecision() {
        Cursor c = new Cursor(Instant.parse("2026-12-04T09:00:00.123456Z"), UUID.randomUUID());
        assertThat(Cursor.decode(c.encode())).isEqualTo(c);
        Cursor beforeEpoch = new Cursor(Instant.parse("1969-12-31T23:59:59.999999Z"), UUID.randomUUID());
        assertThat(Cursor.decode(beforeEpoch.encode())).isEqualTo(beforeEpoch);
        assertThat(Cursor.decode(null)).isNull();
        assertThat(Cursor.decode("")).isNull();
        assertThatThrownBy(() -> Cursor.decode("bm90LWEtY3Vyc29y")).isInstanceOf(ApiException.class);
    }
}
