package ai.researchworkspace.agent.repository;

import ai.researchworkspace.agent.domain.Vocabulary;
import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.core.io.ClassPathResource;
import org.springframework.stereotype.Repository;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

/** Loads {@code contracts/capabilities.yaml}, packaged into the jar from the repo's {@code contracts/} folder. */
@Repository
public class VocabularyRepository {
    static final String LOCATION = "contracts/capabilities.yaml";

    private final Vocabulary vocabulary;

    public VocabularyRepository() {
        this.vocabulary = load(new ClassPathResource(LOCATION));
    }

    public Vocabulary vocabulary() {
        return vocabulary;
    }

    @SuppressWarnings("unchecked")
    static Vocabulary load(ClassPathResource resource) {
        try (InputStream in = resource.getInputStream()) {
            Map<String, Object> raw = new Yaml(new SafeConstructor(new LoaderOptions())).load(in);
            return new Vocabulary(
                    strings((Map<String, Object>) raw.get("capabilities")),
                    strings((Map<String, Object>) raw.get("task_types")),
                    strings((Map<String, Object>) raw.get("prerequisite_types")),
                    new HashSet<>((List<String>) raw.get("prerequisite_severities")));
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + LOCATION, e);
        }
    }

    private static Map<String, String> strings(Map<String, Object> raw) {
        Map<String, String> out = new LinkedHashMap<>();
        raw.forEach((k, v) -> out.put(k, String.valueOf(v)));
        return out;
    }
}
