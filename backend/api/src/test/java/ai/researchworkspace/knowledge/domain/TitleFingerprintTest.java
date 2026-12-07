package ai.researchworkspace.knowledge.domain;

import static org.assertj.core.api.Assertions.assertThat;

import org.junit.jupiter.api.Test;

class TitleFingerprintTest {
    @Test
    void ignoresCaseAccentsAndPunctuation() {
        assertThat(TitleFingerprint.of("Déjà Vu: A  Study of Rice-Blast!"))
                .isEqualTo(TitleFingerprint.of("deja vu a study of rice blast"))
                .isEqualTo("deja vu a study of rice blast");
        assertThat(TitleFingerprint.of(null)).isEmpty();
    }
}
