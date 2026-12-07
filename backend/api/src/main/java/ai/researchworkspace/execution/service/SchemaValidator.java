package ai.researchworkspace.execution.service;

import com.networknt.schema.Error;
import com.networknt.schema.Schema;
import com.networknt.schema.SchemaRegistry;
import com.networknt.schema.SpecificationVersion;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.stereotype.Component;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * JSON Schema validation of agent input and output against the schemas stored with the agent version (blueprint
 * Ch.11.11: "JSON Schema validation of input against the agent version"; "Core re-validates output against the
 * stored JSON schema"). The published schemas are exported from the Pydantic models, so both sides agree.
 */
@Component
public class SchemaValidator {
    private static final int MAX_ERRORS = 10;

    private final SchemaRegistry registry = SchemaRegistry.withDefaultDialect(SpecificationVersion.DRAFT_2020_12);
    private final Map<String, Schema> cache = new ConcurrentHashMap<>();
    private final JsonMapper json;

    public SchemaValidator(JsonMapper json) {
        this.json = json;
    }

    /**
     * Errors as {@code "<path>: <message>"}, at most ten; empty when valid.
     *
     * @param cacheKey identifies the schema (e.g. version id plus "input"); published versions are immutable
     */
    public List<String> validate(String cacheKey, Map<String, Object> schema, Object instance) {
        Schema compiled = cache.computeIfAbsent(cacheKey, k -> registry.getSchema(json.valueToTree(schema)));
        JsonNode node = json.valueToTree(instance);
        List<Error> errors = compiled.validate(node);
        return errors.stream().limit(MAX_ERRORS).map(e -> e.getInstanceLocation() + ": " + e.getMessage()).toList();
    }
}
