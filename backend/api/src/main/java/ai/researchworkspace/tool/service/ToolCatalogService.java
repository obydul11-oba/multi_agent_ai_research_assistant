package ai.researchworkspace.tool.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.tool.domain.ToolManifest;
import ai.researchworkspace.tool.repository.ToolRepository;
import java.util.Collection;
import java.util.EnumMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Central tool catalog (blueprint Ch.16.1, ADR-009). Tools are platform managed: only CI publishes them and only an
 * operator enables or disables them. Tools are executed by the Python ToolGateway, never here (Ch.7.1).
 */
@Service
public class ToolCatalogService {
    private final ToolRepository tools;
    private final AuditService audit;

    public ToolCatalogService(ToolRepository tools, AuditService audit) {
        this.tools = tools;
        this.audit = audit;
    }

    /** Publishes all tools in one transaction; returns how many were created, updated and unchanged. */
    @Transactional
    public Map<ToolManifest.Outcome, Integer> publish(List<ToolManifest> manifests, String actor) {
        Set<String> seen = new HashSet<>();
        for (ToolManifest t : manifests) {
            validate(t);
            if (!seen.add(t.id())) {
                throw ApiException.badRequest("duplicate tool " + t.id());
            }
        }
        Map<ToolManifest.Outcome, Integer> counts = new EnumMap<>(ToolManifest.Outcome.class);
        for (ToolManifest.Outcome o : ToolManifest.Outcome.values()) {
            counts.put(o, 0);
        }
        for (ToolManifest t : manifests) {
            ToolManifest.Outcome outcome = tools.upsert(t);
            counts.merge(outcome, 1, Integer::sum);
            if (outcome != ToolManifest.Outcome.UNCHANGED) {
                audit(actor, "tool.publish", t.id(), Map.of("outcome", outcome.name(), "version", t.version()));
            }
        }
        return counts;
    }

    /** Tool ids among {@code ids} that are known to the catalog (enabled or not). */
    @Transactional(readOnly = true)
    public Set<String> existing(Collection<String> ids) {
        return tools.existing(ids);
    }

    @Transactional(readOnly = true)
    public Set<String> enabledIds() {
        return tools.enabled();
    }

    @Transactional
    public void setEnabled(String toolId, boolean enabled, String actor) {
        if (!tools.setEnabled(toolId, enabled)) {
            throw ApiException.notFound("Tool not found");
        }
        audit(actor, enabled ? "tool.enable" : "tool.disable", toolId, Map.of());
    }

    private static void validate(ToolManifest t) {
        if (t.id() == null || !t.id().matches(ToolManifest.ID_PATTERN)) {
            throw ApiException.badRequest("tool id must match " + ToolManifest.ID_PATTERN + ": " + t.id());
        }
        if (t.sideEffect() == null || t.inputSchema() == null || t.outputSchema() == null) {
            throw ApiException.badRequest(t.id() + ": sideEffect, inputSchema and outputSchema are required");
        }
        if (t.timeoutMs() <= 0 || t.rateLimitPerMin() <= 0) {
            throw ApiException.badRequest(t.id() + ": timeoutMs and rateLimitPerMin must be positive");
        }
        if (isBlank(t.name()) || isBlank(t.description()) || isBlank(t.version())) {
            throw ApiException.badRequest(t.id() + ": name, description and version are required");
        }
    }

    private static boolean isBlank(String s) {
        return s == null || s.isBlank();
    }

    private void audit(String actor, String action, String toolId, Map<String, Object> detail) {
        audit.record(new AuditEvent(ActorType.SERVICE, actor, null, action, "tool", toolId, Outcome.ALLOWED,
                detail, null));
    }
}
