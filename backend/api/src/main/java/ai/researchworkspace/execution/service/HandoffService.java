package ai.researchworkspace.execution.service;

import ai.researchworkspace.agent.domain.AgentView;
import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.execution.domain.Execution;
import ai.researchworkspace.execution.domain.ExecutionErrorCodes;
import ai.researchworkspace.execution.domain.ExecutionEvent;
import ai.researchworkspace.execution.domain.Handoff;
import ai.researchworkspace.execution.repository.ExecutionRepository;
import ai.researchworkspace.execution.repository.HandoffRepository;
import ai.researchworkspace.execution.service.ExecutionService.Accepted;
import ai.researchworkspace.execution.service.ExecutionService.StartCommand;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.ProjectAccess;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Handoffs between agents (blueprint Ch.14.3, Ch.20.8, Workflow E of Ch.27.5). An agent's output names a needed
 * capability; the Core maps it to an enabled agent, keeps only the proposed input fields that agent's schema accepts,
 * and stores a PROPOSED row. Nothing runs until a user accepts, and accepting goes through the normal start path with
 * every check (access, idempotency, quotas, schema, prerequisites).
 */
@Service
public class HandoffService {
    /** Attempts to drop invalid fields before giving up (each pass drops every field an error names). */
    private static final int FILTER_PASSES = 5;

    /** What the run asked for, as the output carries it. */
    public record Proposal(String neededCapability, String reason, Map<String, Object> proposedInput) {}

    /** A user's acceptance: the conversation of the target agent, optionally an edited input or another agent. */
    public record AcceptCommand(UUID conversationId, String agentId, Map<String, Object> input) {}

    private final HandoffRepository handoffs;
    private final ExecutionRepository executions;
    private final ExecutionService executionService;
    private final ExecutionEvents events;
    private final AgentCatalogService agents;
    private final SchemaValidator schemas;
    private final ProjectAccess access;
    private final AuditService audit;
    private final Clock clock;

    public HandoffService(HandoffRepository handoffs, ExecutionRepository executions, ExecutionService executionService,
                          ExecutionEvents events, AgentCatalogService agents, SchemaValidator schemas,
                          ProjectAccess access, AuditService audit, Clock clock) {
        this.handoffs = handoffs;
        this.executions = executions;
        this.executionService = executionService;
        this.events = events;
        this.agents = agents;
        this.schemas = schemas;
        this.access = access;
        this.audit = audit;
        this.clock = clock;
    }

    // ---- propose (worker side, inside the result transaction) -------------------------------------------------

    /**
     * Stores up to {@link Handoff#MAX_PER_EXECUTION} proposals of a completed run and announces each one. A capability
     * no enabled agent offers is stored without a suggestion; invalid input fields are dropped (Workflow E).
     *
     * @return the ids of the stored proposals
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> propose(Execution source, List<Proposal> proposals) {
        List<UUID> ids = new ArrayList<>();
        for (Proposal p : proposals) {
            if (ids.size() == Handoff.MAX_PER_EXECUTION) {
                break;
            }
            String capability = p.neededCapability() == null ? "" : p.neededCapability().strip();
            if (capability.isEmpty() || capability.length() > Handoff.CAPABILITY_MAX) {
                continue;
            }
            String reason = trim(p.reason() == null ? "" : p.reason().strip(), Handoff.REASON_MAX);
            Optional<AgentView> target = suggest(capability, source.agentId());
            Map<String, Object> input = p.proposedInput() == null ? Map.of() : p.proposedInput();
            Map<String, Object> kept = target.map(a -> keepValid(a, input)).orElseGet(LinkedHashMap::new);
            UUID id = handoffs.insert(source.projectId(), source.id(), capability,
                    target.map(AgentView::agentId).orElse(null), reason, kept);
            Map<String, Object> payload = new LinkedHashMap<>();
            payload.put("handoffId", id.toString());
            payload.put("neededCapability", capability);
            payload.put("suggestedAgentId", target.map(AgentView::agentId).orElse(null));
            payload.put("reason", reason);
            events.append(source.id(), ExecutionEvent.HANDOFF_PROPOSED, payload);
            ids.add(id);
        }
        return ids;
    }

    /** The first enabled agent, by id, that offers the capability; never the proposing agent itself. */
    private Optional<AgentView> suggest(String capability, String sourceAgentId) {
        return agents.listEnabled().stream()
                .filter(a -> !a.agentId().equals(sourceAgentId) && a.capabilities().contains(capability))
                .min(Comparator.comparing(AgentView::agentId));
    }

    /**
     * Keeps the fields the target schema declares, then drops every top-level field a validation error names until
     * the rest is valid or nothing more can be dropped. Errors at the root (a missing required field) stay: the user
     * fills those in before accepting, and the start path validates again.
     */
    Map<String, Object> keepValid(AgentView target, Map<String, Object> input) {
        Map<String, Object> kept = new LinkedHashMap<>();
        Object props = target.inputSchema().get("properties");
        input.forEach((k, v) -> {
            if (!(props instanceof Map<?, ?> m) || m.containsKey(k)) {
                kept.put(k, v);
            }
        });
        for (int pass = 0; pass < FILTER_PASSES; pass++) {
            List<String> errors = schemas.validate(target.versionId() + ":input", target.inputSchema(), kept);
            boolean dropped = false;
            for (String error : errors) {
                String field = topLevelField(error);
                if (field != null && kept.remove(field) != null) {
                    dropped = true;
                }
            }
            if (!dropped) {
                break;
            }
        }
        return kept;
    }

    /** {@code "/from_year: ..."}, {@code "$.from_year: ..."} or {@code "$.a[0]: ..."} → the first path segment. */
    static String topLevelField(String error) {
        int colon = error.indexOf(": ");
        String path = colon < 0 ? error : error.substring(0, colon);
        int i = 0;
        while (i < path.length() && "$/.".indexOf(path.charAt(i)) >= 0) {
            i++;
        }
        int end = i;
        while (end < path.length() && "/.[".indexOf(path.charAt(end)) < 0) {
            end++;
        }
        return end > i ? path.substring(i, end) : null;
    }

    // ---- user side ---------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public Page<Handoff> list(UUID userId, UUID projectId, String status, UUID sourceExecutionId, String cursor,
                              Integer limit) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        String s = status == null || status.isBlank() ? null : status.strip();
        if (s != null && !Handoff.STATUSES.contains(s)) {
            throw ApiException.badRequest("status must be one of " + Handoff.STATUSES);
        }
        int size = Page.limit(limit);
        List<Handoff> rows = handoffs.list(projectId, s, sourceExecutionId, Cursor.decode(cursor), size);
        if (rows.size() <= size) {
            return new Page<>(rows, null);
        }
        List<Handoff> page = rows.subList(0, size);
        Handoff last = page.getLast();
        return new Page<>(page, new Cursor(last.createdAt(), last.id()).encode());
    }

    /**
     * Starts the suggested agent through the normal path. A quota refusal (429) rolls everything back, so the
     * proposal stays open. Repeating an accepted call with the same Idempotency-Key returns the same execution.
     */
    @Transactional
    public Accepted accept(UUID userId, UUID projectId, UUID handoffId, String idempotencyKey, AcceptCommand cmd) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        Handoff h = handoffs.lock(projectId, handoffId).orElseThrow(() -> ApiException.notFound("Handoff not found"));
        if (Handoff.ACCEPTED.equals(h.status()) && idempotencyKey != null) {
            Optional<Accepted> same = executions.findByIdempotencyKey(userId, idempotencyKey)
                    .filter(x -> x.id().equals(h.targetExecutionId()))
                    .map(x -> new Accepted(x.id(), x.status(), "/api/v1/executions/" + x.id() + "/events", null));
            if (same.isPresent()) {
                return same.get();
            }
        }
        requireOpen(h);
        String agentId = cmd.agentId() != null && !cmd.agentId().isBlank() ? cmd.agentId() : h.suggestedAgentId();
        if (agentId == null) {
            throw new ApiException(422, ExecutionErrorCodes.NO_SUGGESTED_AGENT,
                    "No enabled agent offers " + h.neededCapability() + "; choose an agent to accept this handoff");
        }
        Map<String, Object> input = cmd.input() != null ? cmd.input() : h.proposedInput();
        Accepted started = executionService.start(userId, projectId, idempotencyKey,
                new StartCommand(agentId, cmd.conversationId(), null, input));
        handoffs.accept(h.id(), started.executionId(), userId);
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), projectId, "handoff.accept", "handoff",
                h.id().toString(), Outcome.ALLOWED,
                Map.of("agentId", agentId, "executionId", started.executionId().toString()), null));
        return started;
    }

    @Transactional
    public void decline(UUID userId, UUID projectId, UUID handoffId) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        Handoff h = handoffs.lock(projectId, handoffId).orElseThrow(() -> ApiException.notFound("Handoff not found"));
        requireOpen(h);
        handoffs.decline(h.id(), userId);
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), projectId, "handoff.decline", "handoff",
                h.id().toString(), Outcome.ALLOWED, Map.of("capability", h.neededCapability()), null));
    }

    /** PROPOSED rows past their 14 days become EXPIRED (Ch.14.3). */
    @Transactional
    public int expireOld() {
        return handoffs.expireBefore(clock.instant().minus(Handoff.TTL));
    }

    private void requireOpen(Handoff h) {
        if (!Handoff.PROPOSED.equals(h.status())) {
            throw ApiException.conflict(ExecutionErrorCodes.HANDOFF_CLOSED, "This handoff is " + h.status());
        }
        if (h.expiredAt(Instant.now(clock))) {
            throw ApiException.conflict(ExecutionErrorCodes.HANDOFF_CLOSED, "This handoff has expired");
        }
    }

    private static String trim(String s, int max) {
        return s.length() <= max ? s : s.substring(0, max - 1) + "…";
    }
}
