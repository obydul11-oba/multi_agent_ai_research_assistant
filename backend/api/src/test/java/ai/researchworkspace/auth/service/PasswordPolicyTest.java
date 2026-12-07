package ai.researchworkspace.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatCode;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.researchworkspace.common.domain.ApiException;
import org.junit.jupiter.api.Test;

class PasswordPolicyTest {
    static final PasswordPolicy POLICY = new PasswordPolicy();

    @Test
    void breachedListIsLoaded() {
        assertThat(POLICY.listSize()).isGreaterThan(40_000);
    }

    @Test
    void acceptsALongUnlistedPassphrase() {
        assertThatCode(() -> POLICY.check("correct horse battery staple", "r@example.org")).doesNotThrowAnyException();
    }

    @Test
    void rejectsShortAndOverlongPasswords() {
        assertThatThrownBy(() -> POLICY.check("short-pass1", "r@example.org"))
                .isInstanceOf(ApiException.class).hasMessageContaining("12-128");
        assertThatThrownBy(() -> POLICY.check("x".repeat(129), "r@example.org"))
                .isInstanceOf(ApiException.class);
    }

    @Test
    void rejectsBreachedPasswordsCaseInsensitively() {
        assertThatThrownBy(() -> POLICY.check("Qwertyuiop123", "r@example.org"))
                .isInstanceOf(ApiException.class).hasMessageContaining("breached");
        assertThatThrownBy(() -> POLICY.check("!QAZ2WSX#EDC", "r@example.org"))
                .isInstanceOf(ApiException.class).hasMessageContaining("breached");
    }

    @Test
    void rejectsPasswordContainingEmailLocalPart() {
        assertThatThrownBy(() -> POLICY.check("rimahossain-is-great", "rimahossain@example.org"))
                .isInstanceOf(ApiException.class).hasMessageContaining("email");
    }

    @Test
    void countsCodePointsNotUtf16Units() {
        // 12 emoji = 24 UTF-16 units but 12 characters: accepted.
        assertThatCode(() -> POLICY.check("😀".repeat(12), "r@example.org")).doesNotThrowAnyException();
    }
}
