package ai.researchworkspace.user.domain;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import ai.researchworkspace.common.domain.ApiException;
import java.util.HashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PreferencesTest {

    @Test
    void mergesKnownKeysAndRemovesNulls() {
        Map<String, Object> patch = new HashMap<>();
        patch.put("citationStyle", "ieee");
        patch.put("answerLength", null);
        Map<String, Object> merged = Preferences.merge(Map.of("citationStyle", "apa", "answerLength", "long"), patch);
        assertThat(merged).containsExactlyEntriesOf(Map.of("citationStyle", "ieee"));
    }

    @Test
    void rejectsUnknownKeysAndValues() {
        assertThatThrownBy(() -> Preferences.merge(Map.of(), Map.of("theme", "dark")))
                .isInstanceOf(ApiException.class).hasMessageContaining("not a known preference");
        assertThatThrownBy(() -> Preferences.merge(Map.of(), Map.of("citationStyle", "klingon")))
                .isInstanceOf(ApiException.class).hasMessageContaining("must be one of");
        assertThatThrownBy(() -> Preferences.merge(Map.of(), Map.of("citationStyle", 7)))
                .isInstanceOf(ApiException.class);
    }
}
