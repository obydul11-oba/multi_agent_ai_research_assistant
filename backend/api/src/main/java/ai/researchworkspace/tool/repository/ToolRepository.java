package ai.researchworkspace.tool.repository;

import ai.researchworkspace.tool.domain.ToolManifest;
import ai.researchworkspace.tool.domain.ToolManifest.Outcome;
import java.util.Collection;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/** Data layer for {@code tools}. */
@Repository
public class ToolRepository {
    private final JdbcClient jdbc;
    private final JsonMapper json;

    public ToolRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /**
     * Inserts or updates one tool. The update runs only when something changed; {@code enabled} is set on insert
     * and left alone on update.
     */
    public Outcome upsert(ToolManifest t) {
        Optional<Boolean> inserted = jdbc.sql("""
                INSERT INTO tools (id, name, description, version, side_effect, input_schema, output_schema,
                                   timeout_ms, rate_limit_per_min, enabled)
                VALUES (:id, :name, :description, :version, :sideEffect, cast(:in AS jsonb), cast(:out AS jsonb),
                        :timeout, :rate, :enabled)
                ON CONFLICT (id) DO UPDATE SET
                    name = EXCLUDED.name, description = EXCLUDED.description, version = EXCLUDED.version,
                    side_effect = EXCLUDED.side_effect, input_schema = EXCLUDED.input_schema,
                    output_schema = EXCLUDED.output_schema, timeout_ms = EXCLUDED.timeout_ms,
                    rate_limit_per_min = EXCLUDED.rate_limit_per_min, updated_at = now()
                WHERE (tools.name, tools.description, tools.version, tools.side_effect, tools.input_schema,
                       tools.output_schema, tools.timeout_ms, tools.rate_limit_per_min)
                      IS DISTINCT FROM
                      (EXCLUDED.name, EXCLUDED.description, EXCLUDED.version, EXCLUDED.side_effect,
                       EXCLUDED.input_schema, EXCLUDED.output_schema, EXCLUDED.timeout_ms,
                       EXCLUDED.rate_limit_per_min)
                RETURNING (xmax = 0) AS inserted
                """)
                .param("id", t.id()).param("name", t.name()).param("description", t.description())
                .param("version", t.version()).param("sideEffect", t.sideEffect().name())
                .param("in", json.writeValueAsString(t.inputSchema()))
                .param("out", json.writeValueAsString(t.outputSchema()))
                .param("timeout", t.timeoutMs()).param("rate", t.rateLimitPerMin()).param("enabled", t.enabled())
                .query(Boolean.class).optional();
        return inserted.map(i -> i ? Outcome.CREATED : Outcome.UPDATED).orElse(Outcome.UNCHANGED);
    }

    /** The subset of {@code ids} that exist in the catalog. */
    public Set<String> existing(Collection<String> ids) {
        if (ids.isEmpty()) {
            return Set.of();
        }
        return jdbc.sql("SELECT id FROM tools WHERE id IN (:ids)").param("ids", List.copyOf(ids))
                .query(String.class).list().stream().collect(Collectors.toSet());
    }

    public Set<String> enabled() {
        return Set.copyOf(jdbc.sql("SELECT id FROM tools WHERE enabled").query(String.class).list());
    }

    public boolean setEnabled(String id, boolean enabled) {
        return jdbc.sql("UPDATE tools SET enabled = :e, updated_at = now() WHERE id = :id")
                .param("id", id).param("e", enabled).update() == 1;
    }
}
