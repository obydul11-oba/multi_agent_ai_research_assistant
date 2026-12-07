package ai.researchworkspace.agent.service;

import ai.researchworkspace.agent.domain.AgentErrorCodes;
import ai.researchworkspace.agent.domain.AgentManifest;
import ai.researchworkspace.agent.domain.AgentManifest.Outcome;
import ai.researchworkspace.agent.domain.AgentRuntimeVersion;
import ai.researchworkspace.agent.domain.AgentView;
import ai.researchworkspace.agent.domain.Vocabulary;
import ai.researchworkspace.agent.repository.AgentRepository;
import ai.researchworkspace.agent.repository.AgentRepository.VersionRef;
import ai.researchworkspace.agent.repository.VocabularyRepository;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.tool.service.ToolCatalogService;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * The Agent Registry on the Core side (blueprint Ch.9): publishing, activation and the enabled catalog.
 *
 * <ul>
 *   <li>Published versions are immutable (ADR-008): re-publishing the same {@code (id, version)} with the same hash
 *       is a harmless no-op; with a different hash it is 409 {@code VERSION_IMMUTABLE}.</li>
 *   <li>Publishing never enables anything; an operator activates a version (Ch.9.4).</li>
 *   <li>Every capability, task type, prerequisite type and tool must be known (closed vocabulary, Ch.9.6).</li>
 *   <li>The enabled catalog is cached for 60 s (Ch.9.4 "Java caches the enabled catalog (60 s)") and refreshed at
 *       once on this instance after any change.</li>
 * </ul>
 * There is no user-facing write path to agents (Ch.5.1 decision 3).
 */
@Service
public class AgentCatalogService {
    static final Duration CACHE_TTL = Duration.ofSeconds(60);

    private record Snapshot(List<AgentView> agents, Instant loadedAt) {}

    private final AgentRepository agents;
    private final VocabularyRepository vocabulary;
    private final ToolCatalogService tools;
    private final AuditService audit;
    private final Clock clock;
    private volatile Snapshot snapshot;

    public AgentCatalogService(AgentRepository agents, VocabularyRepository vocabulary, ToolCatalogService tools,
                               AuditService audit, Clock clock) {
        this.agents = agents;
        this.vocabulary = vocabulary;
        this.tools = tools;
        this.audit = audit;
        this.clock = clock;
    }

    public Vocabulary vocabulary() {
        return vocabulary.vocabulary();
    }

    /** Validates every manifest first, then publishes all of them in one transaction. */
    @Transactional
    public List<AgentManifest.Result> publish(List<AgentManifest> manifests, String actor) {
        Set<String> seen = new HashSet<>();
        Set<String> toolIds = new HashSet<>();
        for (AgentManifest m : manifests) {
            validate(m);
            if (!seen.add(m.id() + "@" + m.version())) {
                throw invalid("duplicate manifest " + m.id() + "@" + m.version());
            }
            toolIds.addAll(m.tools().keySet());
        }
        Set<String> known = tools.existing(toolIds);
        for (AgentManifest m : manifests) {
            for (String tool : m.tools().keySet()) {
                if (!known.contains(tool)) {
                    throw invalid(m.id() + ": unknown tool " + tool + " (publish tools first)");
                }
            }
        }

        List<AgentManifest.Result> results = new ArrayList<>();
        for (AgentManifest m : manifests) {
            Optional<VersionRef> existing = agents.findVersion(m.id(), m.version());
            if (existing.isPresent()) {
                if (!existing.get().manifestSha256().equals(m.manifestSha256())) {
                    throw ApiException.conflict(AgentErrorCodes.VERSION_IMMUTABLE, m.id() + "@" + m.version()
                            + " is already published with a different manifest; bump the version");
                }
                results.add(new AgentManifest.Result(m.id(), m.version(), Outcome.UNCHANGED));
                continue;
            }
            agents.upsertAgent(m.id(), m.name(), m.description());
            agents.insertVersion(m);
            audit(actor, "agent.publish", m.id(), Map.of("version", m.version(), "sha256", m.manifestSha256()));
            results.add(new AgentManifest.Result(m.id(), m.version(), Outcome.CREATED));
        }
        invalidate();
        return results;
    }

    /** Sets {@code version} as current and enables the agent (Ch.9.4 "Roll out" / "Roll back"). */
    @Transactional
    public void activate(String agentId, String version, String actor) {
        UUID versionId = agents.findVersion(agentId, version).map(VersionRef::id)
                .orElseThrow(() -> new ApiException(404, AgentErrorCodes.AGENT_VERSION_NOT_FOUND,
                        agentId + "@" + version + " is not published"));
        if (!agents.activate(agentId, versionId)) {
            throw new ApiException(404, AgentErrorCodes.AGENT_VERSION_NOT_FOUND, agentId + "@" + version);
        }
        audit(actor, "agent.activate", agentId, Map.of("version", version));
        invalidate();
    }

    /** Disabling blocks new executions at once; running ones finish (Ch.9.4 "Enable and disable"). */
    @Transactional
    public void setEnabled(String agentId, boolean enabled, String actor) {
        if (!agents.exists(agentId)) {
            throw ApiException.notFound("Agent not found");
        }
        if (enabled && agents.currentVersionId(agentId).isEmpty()) {
            throw ApiException.conflict(AgentErrorCodes.NO_CURRENT_VERSION, "Activate a version first");
        }
        agents.setEnabled(agentId, enabled);
        audit(actor, enabled ? "agent.enable" : "agent.disable", agentId, Map.of());
        invalidate();
    }

    /** Enabled agents at their current version (cached). */
    public List<AgentView> listEnabled() {
        Snapshot s = snapshot;
        if (s == null || s.loadedAt().plus(CACHE_TTL).isBefore(clock.instant())) {
            s = new Snapshot(List.copyOf(agents.enabledCatalog()), clock.instant());
            snapshot = s;
        }
        return s.agents();
    }

    /** An enabled agent, or 404: disabled and unknown agents look the same to users. */
    public AgentView getEnabled(String agentId) {
        return listEnabled().stream().filter(a -> a.agentId().equals(agentId)).findFirst()
                .orElseThrow(() -> ApiException.notFound("Agent not found"));
    }

    /** Tools an agent can actually use right now: granted by its manifest and enabled in the catalog (Ch.5.1 #4). */
    public Map<String, Integer> effectiveTools(AgentView agent) {
        return effectiveTools(agent.tools());
    }

    /** A published version by id (uncached; executions pin the version they started with). */
    public AgentRuntimeVersion runtimeVersion(UUID versionId) {
        return agents.runtimeVersion(versionId)
                .orElseThrow(() -> new IllegalStateException("agent version not found: " + versionId));
    }

    /** Tools granted to a version that are enabled in the catalog right now (Ch.5.1 #4, Ch.16.4). */
    public Map<String, Integer> effectiveTools(Map<String, Integer> granted) {
        Set<String> enabled = tools.enabledIds();
        Map<String, Integer> out = new java.util.TreeMap<>();
        granted.forEach((tool, max) -> {
            if (enabled.contains(tool)) {
                out.put(tool, max);
            }
        });
        return out;
    }

    public void invalidate() {
        snapshot = null;
    }

    private void validate(AgentManifest m) {
        Vocabulary v = vocabulary.vocabulary();
        String id = m.id() == null ? "?" : m.id();
        if (m.id() == null || !m.id().matches(AgentManifest.ID_PATTERN)) {
            throw invalid("agent id must match " + AgentManifest.ID_PATTERN + ": " + m.id());
        }
        if (m.version() == null || !m.version().matches(AgentManifest.VERSION_PATTERN)) {
            throw invalid(id + ": version must be semantic (MAJOR.MINOR.PATCH)");
        }
        if (m.manifestSha256() == null || !m.manifestSha256().matches(AgentManifest.SHA256_PATTERN)) {
            throw invalid(id + ": manifestSha256 must be 64 lower-case hex characters");
        }
        for (String field : new String[] {m.name(), m.description(), m.role(), m.instructions()}) {
            if (field == null || field.isBlank()) {
                throw invalid(id + ": name, description, role and instructions are required");
            }
        }
        if (m.model() == null || m.execution() == null || m.inputSchema() == null || m.outputSchema() == null) {
            throw invalid(id + ": model, execution, inputSchema and outputSchema are required");
        }
        if (m.capabilities() == null || m.capabilities().isEmpty()) {
            throw invalid(id + ": at least one capability is required");
        }
        for (String c : m.capabilities()) {
            if (!v.capabilities().containsKey(c)) {
                throw invalid(id + ": unknown capability " + c);
            }
        }
        if (m.taskTypes() == null || m.taskTypes().isEmpty()) {
            throw invalid(id + ": at least one task type is required");
        }
        for (String t : m.taskTypes()) {
            if (!v.taskTypes().containsKey(t)) {
                throw invalid(id + ": unknown task type " + t);
            }
        }
        if (m.tools() == null) {
            throw invalid(id + ": tools is required (may be empty)");
        }
        m.tools().forEach((tool, max) -> {
            if (max == null || max <= 0) {
                throw invalid(id + ": tool " + tool + " needs a positive call budget");
            }
        });
        if (m.prerequisites() != null) {
            for (Map<String, Object> p : m.prerequisites()) {
                validatePrerequisite(id, p, m.capabilities(), v);
            }
        }
    }

    @SuppressWarnings("unchecked")
    private static void validatePrerequisite(String id, Map<String, Object> p, List<String> capabilities,
                                             Vocabulary v) {
        if (!v.prerequisiteTypes().containsKey(String.valueOf(p.get("type")))) {
            throw invalid(id + ": unknown prerequisite type " + p.get("type"));
        }
        if (!v.severities().contains(String.valueOf(p.get("severity")))) {
            throw invalid(id + ": prerequisite severity must be one of " + v.severities());
        }
        if (!(p.get("minimum") instanceof Number n) || n.intValue() < 1) {
            throw invalid(id + ": prerequisite minimum must be a positive number");
        }
        Object capability = p.get("capability");
        if (capability != null && !capabilities.contains(String.valueOf(capability))) {
            throw invalid(id + ": prerequisite scoped to capability " + capability + " that the agent lacks");
        }
        Object anyOf = p.get("anyOf");
        if (anyOf instanceof List<?> alternatives) {
            for (Object alt : alternatives) {
                if (!(alt instanceof Map<?, ?> a) || !v.prerequisiteTypes().containsKey(String.valueOf(a.get("type")))) {
                    throw invalid(id + ": invalid prerequisite alternative " + alt);
                }
            }
        } else if (anyOf != null) {
            throw invalid(id + ": prerequisite anyOf must be a list");
        }
    }

    private static ApiException invalid(String message) {
        return new ApiException(400, AgentErrorCodes.INVALID_MANIFEST, message);
    }

    private void audit(String actor, String action, String agentId, Map<String, Object> detail) {
        audit.record(new AuditEvent(ActorType.SERVICE, actor, null, action, "agent", agentId,
                AuditEvent.Outcome.ALLOWED, detail, null));
    }
}
