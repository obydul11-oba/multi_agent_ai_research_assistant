package ai.researchworkspace.knowledge.domain;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;

/** Ch.24.2 claim classification. */
class ClaimRulesTest {

    static ClaimRules.Outcome of(String type, String... verdicts) {
        return ClaimRules.classify(type, verdicts.length > 0, List.of(verdicts));
    }

    @Test
    void supportedNeedsALocatedSupportingQuote() {
        assertThat(of("SUPPORTED", "SUPPORTS")).isEqualTo(new ClaimRules.Outcome("SUPPORTED", false, null));
        assertThat(of("SUPPORTED")).isEqualTo(new ClaimRules.Outcome("UNVERIFIED", false, "QUOTE_NOT_LOCATED"));
        assertThat(of("SUPPORTED", "PARTIAL"))
                .isEqualTo(new ClaimRules.Outcome("INTERPRETATION", false, "PARTIAL_SUPPORT"));
        assertThat(of("SUPPORTED", "NOT_ADDRESSED"))
                .isEqualTo(new ClaimRules.Outcome("UNVERIFIED", false, "NOT_ADDRESSED"));
        assertThat(of("SUPPORTED", "PARTIAL", "SUPPORTS").findingType()).isEqualTo("SUPPORTED");
    }

    @Test
    void uncheckedEvidenceDoesNotDowngrade() {
        assertThat(of("SUPPORTED", "UNCHECKED")).isEqualTo(new ClaimRules.Outcome("SUPPORTED", false, null));
        assertThat(of("SUPPORTED", "UNCHECKED", "PARTIAL").findingType()).isEqualTo("INTERPRETATION");
    }

    @Test
    void contradictionFlagsAndDowngradesExceptHypothesesAndUnverified() {
        assertThat(of("SUPPORTED", "SUPPORTS", "CONTRADICTS"))
                .isEqualTo(new ClaimRules.Outcome("UNVERIFIED", true, "CONTRADICTED"));
        assertThat(of("INTERPRETATION", "CONTRADICTS"))
                .isEqualTo(new ClaimRules.Outcome("UNVERIFIED", true, "CONTRADICTED"));
        assertThat(of("HYPOTHESIS", "CONTRADICTS")).isEqualTo(new ClaimRules.Outcome("HYPOTHESIS", true, null));
        assertThat(of("UNVERIFIED", "CONTRADICTS")).isEqualTo(new ClaimRules.Outcome("UNVERIFIED", true, null));
    }

    @Test
    void otherTypesKeepTheirType() {
        assertThat(of("INTERPRETATION")).isEqualTo(new ClaimRules.Outcome("INTERPRETATION", false, null));
        assertThat(of("HYPOTHESIS", "NOT_ADDRESSED").findingType()).isEqualTo("HYPOTHESIS");
    }

    @Test
    void quotesAreLocatedIgnoringCaseAndWhitespace() {
        assertThat(ClaimRules.normalise("  Rice\n blast\tDETECTION ")).isEqualTo("rice blast detection");
    }
}
