package ai.researchworkspace.execution.service;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

/** The field named by a validation error, whichever path style the validator uses. */
class HandoffServiceTest {
    @Test
    void topLevelFieldOfAnError() {
        assertThat(HandoffService.topLevelField("/from_year: must be at most 2100")).isEqualTo("from_year");
        assertThat(HandoffService.topLevelField("$.max_results: must be at least 1")).isEqualTo("max_results");
        assertThat(HandoffService.topLevelField("$.include_criteria[3]: too long")).isEqualTo("include_criteria");
        assertThat(HandoffService.topLevelField("/a/b: bad")).isEqualTo("a");
        assertThat(HandoffService.topLevelField("$: required property 'query' not found")).isNull();
        assertThat(HandoffService.topLevelField(": something at the root")).isNull();
    }
}
