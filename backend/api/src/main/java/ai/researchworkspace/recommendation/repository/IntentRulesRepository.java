package ai.researchworkspace.recommendation.repository;

import ai.researchworkspace.recommendation.domain.IntentRules;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Repository;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Loads {@code contracts/intent-rules.yaml}, packaged into the jar from the repo's {@code contracts/} folder. */
@Repository
public class IntentRulesRepository {
    static final String LOCATION = "contracts/intent-rules.yaml";

    private final IntentRules rules;

    public IntentRulesRepository() {
        try (InputStream in = new ClassPathResource(LOCATION).getInputStream()) {
            Map<String, Object> raw = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
            this.rules = IntentRules.of(raw);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + LOCATION, e);
        }
    }

    public IntentRules rules() {
        return rules;
    }
}
