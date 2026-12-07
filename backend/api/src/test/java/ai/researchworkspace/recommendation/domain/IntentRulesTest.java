package ai.researchworkspace.recommendation.domain;

import static org.assertj.core.api.Assertions.assertThat;

import ai.researchworkspace.recommendation.repository.IntentRulesRepository;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import org.junit.jupiter.api.Test;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** The rules fallback (Ch.8.1), on the same file and fixture as the runtime's {@code tests/test_intent.py}. */
class IntentRulesTest {
    final IntentRules rules = new IntentRulesRepository().rules();

    @Test
    void reproducesTheWorkedExampleWeights() {
        var r = rules.analyse("Compare the methods in my 8 uploaded papers on rice disease detection and tell me "
                + "what is still missing.");
        assertThat(r.primary()).isEqualTo("COMPARE_LITERATURE");
        assertThat(r.secondary()).containsExactly("IDENTIFY_GAPS");
        assertThat(r.capabilities()).containsExactlyInAnyOrderEntriesOf(Map.of(
                "literature.compare", 1.0, "literature.summarize", 1.0, "gap.identify", 0.5));
    }

    @Test
    void wholeWordsAndPrefixes() {
        assertThat(rules.analyse("Please rewrite my abstract").primary()).isEqualTo("REVISE_WRITING");
        assertThat(rules.analyse("a comparison of two studies").primary()).isEqualTo("COMPARE_LITERATURE");
        assertThat(rules.analyse("What is a good pasta recipe?").matched()).isFalse();
    }

    @Test
    @SuppressWarnings("unchecked")
    void everyLabelledRequestReadsAsLabelled() throws Exception {
        Map<String, Object> raw = new Yaml(new SafeConstructor(new LoaderOptions()))
                .load(Files.readString(Path.of("../../evals/recommendation/requests.yaml")));
        List<String> wrong = new ArrayList<>();
        for (Object o : (List<Object>) raw.get("requests")) {
            Map<String, Object> c = (Map<String, Object>) o;
            String got = rules.analyse((String) c.get("text")).primary();
            if (!Objects.equals(got, c.get("rules_primary"))) {
                wrong.add(c.get("text") + " -> " + got);
            }
        }
        assertThat(wrong).isEmpty();
    }
}
