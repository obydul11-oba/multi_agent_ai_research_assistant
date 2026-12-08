package ai.researchworkspace.execution.service;

import ai.researchworkspace.agent.domain.AgentRuntimeVersion;
import ai.researchworkspace.agent.domain.AgentView;
import ai.researchworkspace.agent.domain.Prerequisites;
import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.common.domain.ErrorCodes;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.conversation.service.ConversationService;
import ai.researchworkspace.document.service.DocumentQueries;
import ai.researchworkspace.data.domain.DataFileErrorCodes;
import ai.researchworkspace.data.service.DataFileService;
import ai.researchworkspace.execution.domain.Execution;
import ai.researchworkspace.execution.domain.ExecutionErrorCodes;
import ai.researchworkspace.execution.domain.ExecutionLimits;
import ai.researchworkspace.execution.domain.ExecutionOutput;
import ai.researchworkspace.execution.domain.ExecutionStatus;
import ai.researchworkspace.execution.repository.ExecutionRedis;
import ai.researchworkspace.execution.repository.ExecutionRepository;
import ai.researchworkspace.knowledge.service.KnowledgeQueries;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.ProjectAccess;
import ai.researchworkspace.project.service.ProjectService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Execution Manager, public side (blueprint Ch.11.11, Ch.13, Ch.20.7, Appendix D ExecutionService). Starting a run
 * validates the request, writes the execution and its outbox message in one transaction and returns at once; the
 * relay hands the run to a worker. Nothing holds an HTTP request open (Ch.13.3).
 */
@Service
public class ExecutionService {
    public static final int ANSWER_MAX = 4_000;

    /** A start request (Appendix D {@code StartExecutionRequest}). */
    public record StartCommand(String agentId, UUID conversationId, UUID recommendationId, Map<String, Object> input) {}

    public record Accepted(UUID executionId, ExecutionStatus status, String eventsUrl, UUID resumedFromId) {}

    /** An execution with its output, if one was stored. */
    public record Details(Execution execution, Optional<ExecutionOutput> output) {}

    private final ExecutionRepository executions;
    private final ExecutionLifecycle lifecycle;
    private final ExecutionRedis redis;
    private final ProjectAccess access;
    private final ProjectService projects;
    private final AgentCatalogService agents;
    private final ConversationService conversations;
    private final DocumentQueries documents;
    private final KnowledgeQueries knowledge;
    private final SchemaValidator schemas;
    private final AuditService audit;
    private final ExecutionLimits limits;
    private final JsonMapper json;

    private final DataFileService dataFiles;

    public ExecutionService(ExecutionRepository executions, ExecutionLifecycle lifecycle, ExecutionRedis redis,
                            ProjectAccess access, ProjectService projects, AgentCatalogService agents,
                            ConversationService conversations, DocumentQueries documents, KnowledgeQueries knowledge,
                            SchemaValidator schemas, AuditService audit, ExecutionLimits limits, JsonMapper json,
                            DataFileService dataFiles) {
        this.dataFiles = dataFiles;
        this.executions = executions;
        this.lifecycle = lifecycle;
        this.redis = redis;
        this.access = access;
        this.projects = projects;
        this.agents = agents;
        this.conversations = conversations;
        this.documents = documents;
        this.knowledge = knowledge;
        this.schemas = schemas;
        this.audit = audit;
        this.limits = limits;
        this.json = json;
    }

    // ---- start ------------------------------------------------------------------------------------------------

    /** The execution row and its outbox message commit together or not at all (Appendix D). */
    @Transactional
    public Accepted start(UUID userId, UUID projectId, String idempotencyKey, StartCommand req) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);   // first: outsiders learn nothing (404)
        requireKey(idempotencyKey);
        executions.lockUser(userId);

        Map<String, Object> canonical = new TreeMap<>();
        canonical.put("agentId", req.agentId());
        canonical.put("conversationId", String.valueOf(req.conversationId()));
        canonical.put("recommendationId", String.valueOf(req.recommendationId()));
        canonical.put("input", req.input());
        String hash = sha256(projectId + json.writeValueAsString(sorted(canonical)));
        Optional<Accepted> replay = replay(userId, idempotencyKey, hash);
        if (replay.isPresent()) {
            return replay.get();
        }
        return create(userId, projectId, idempotencyKey, hash, req, null);
    }

    /** Resume creates a new execution from a FAILED one (Ch.13.3, Ch.20.7); the source is never reopened. */
    @Transactional
    public Accepted resume(UUID userId, UUID sourceId, String idempotencyKey) {
        Execution source = visible(userId, sourceId);
        access.requireActive(userId, source.projectId(), ProjectRole.EDITOR);
        requireKey(idempotencyKey);
        executions.lockUser(userId);
        String hash = sha256(source.projectId() + "resume:" + sourceId);
        Optional<Accepted> replay = replay(userId, idempotencyKey, hash);
        if (replay.isPresent()) {
            return replay.get();
        }
        if (source.status() != ExecutionStatus.FAILED) {
            throw ApiException.conflict(ExecutionErrorCodes.NOT_RESUMABLE, "Only a FAILED execution can be resumed");
        }
        return create(userId, source.projectId(), idempotencyKey, hash,
                new StartCommand(source.agentId(), source.conversationId(), null, source.input()), source.id());
    }

    private Optional<Accepted> replay(UUID userId, String key, String hash) {
        return executions.findByIdempotencyKey(userId, key).map(previous -> {
            if (!previous.requestHash().equals(hash)) {
                throw new ApiException(422, ExecutionErrorCodes.IDEMPOTENCY_KEY_REUSED,
                        "This key was already used with a different request");
            }
            Execution e = executions.find(previous.id()).orElseThrow();
            return accepted(e.id(), e.status(), e.resumedFromId());
        });
    }

    private Accepted create(UUID userId, UUID projectId, String key, String hash, StartCommand req, UUID resumedFrom) {
        if (executions.countActiveForUser(userId) >= limits.maxActivePerUser()) {
            throw new ApiException(429, ExecutionErrorCodes.CONCURRENCY_LIMIT, "Wait for a running execution to finish");
        }
        AgentView agent;
        try {
            agent = agents.getEnabled(req.agentId());
        } catch (ApiException e) {
            throw ApiException.conflict(ExecutionErrorCodes.AGENT_UNAVAILABLE, "Agent is disabled or unknown");
        }
        AgentRuntimeVersion version = agents.runtimeVersion(agent.versionId());

        conversations.requireOwnThread(userId, projectId, req.conversationId(), req.agentId());
        if (executions.activeInConversation(req.conversationId())) {
            throw new ApiException(429, ExecutionErrorCodes.CONCURRENCY_LIMIT,
                    "This conversation already has an unfinished execution");
        }
        if (executions.costTodayMicroUsd(userId) >= limits.dailyCostCapMicroUsd()) {
            throw new ApiException(429, ExecutionErrorCodes.COST_CAP, "Daily model spending limit reached");
        }

        Map<String, Object> input = req.input() == null ? Map.of() : req.input();
        List<String> errors = schemas.validate(version.versionId() + ":input", version.inputSchema(), input);
        if (!errors.isEmpty()) {
            throw new ApiException(400, ErrorCodes.VALIDATION_FAILED, "input does not match the agent's schema: "
                    + String.join("; ", errors));
        }
        checkDocuments(projectId, input);
        checkDataFile(projectId, input);
        checkSources(projectId, input);
        var facts = new Prerequisites.ProjectFacts(documents.usableCount(projectId),
                knowledge.approvedFindings(projectId), projects.hasResearchTopic(projectId),
                dataFiles.readyCount(projectId));
        var blocking = Prerequisites.blocking(version.prerequisites(), facts);
        if (!blocking.isEmpty()) {
            throw ApiException.conflict(ExecutionErrorCodes.PREREQUISITE_MISSING, "Missing: " + blocking.stream()
                    .map(m -> m.type() + " (at least " + m.minimum() + ")").collect(Collectors.joining(", ")));
        }
        if (req.recommendationId() != null) {
            if (!executions.recommendationMatches(projectId, req.recommendationId(), req.agentId())) {
                throw ApiException.badRequest("recommendationId does not refer to a recommendation of this agent");
            }
            executions.markRecommendationSelected(projectId, req.recommendationId());
        }

        UUID id = UUID.randomUUID();
        executions.insert(id, projectId, req.conversationId(), userId, req.agentId(), version.versionId(),
                req.recommendationId(), resumedFrom, input, key, hash, version.maxAttempts(),
                limits.executionDeadline());
        lifecycle.enqueueRun(id, Duration.ZERO);
        lifecycle.status(id, ExecutionStatus.CREATED, Map.of());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("agentId", req.agentId());
        detail.put("agentVersion", version.version());
        if (resumedFrom != null) {
            detail.put("resumedFromId", resumedFrom.toString());
        }
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), projectId,
                resumedFrom == null ? "execution.start" : "execution.resume", "execution", id.toString(),
                Outcome.ALLOWED, detail, null));
        return accepted(id, ExecutionStatus.CREATED, resumedFrom);
    }

    /** Documents referenced by the input must belong to the project and be usable (Ch.20.7 validation). */
    /** A {@code data_file_id} in the input must name a READY data file of this project (FR-18). */
    private void checkDataFile(UUID projectId, Map<String, Object> input) {
        if (!(input.get("data_file_id") instanceof String s)) {
            return;
        }
        UUID id;
        try {
            id = UUID.fromString(s);
        } catch (IllegalArgumentException e) {
            throw ApiException.badRequest("data_file_id is not a UUID: " + s);
        }
        var file = dataFiles.find(projectId, id)
                .orElseThrow(() -> ApiException.badRequest("data file not found in this project: " + id));
        if (!file.ready()) {
            throw ApiException.conflict(DataFileErrorCodes.DATA_FILE_NOT_READY,
                    "The data file is " + file.status().toLowerCase(java.util.Locale.ROOT) + ", not ready");
        }
    }

    /** {@code allowed_source_ids} (Academic Writing, Ch.12.10) must name sources of this project. */
    private void checkSources(UUID projectId, Map<String, Object> input) {
        if (!(input.get("allowed_source_ids") instanceof List<?> list) || list.isEmpty()) {
            return;
        }
        Set<UUID> ids = new LinkedHashSet<>();
        for (Object o : list) {
            try {
                ids.add(UUID.fromString(String.valueOf(o)));
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("source id is not a UUID: " + o);
            }
        }
        Set<UUID> known = knowledge.sourcesInProject(projectId, ids);
        List<UUID> unknown = ids.stream().filter(i -> !known.contains(i)).toList();
        if (!unknown.isEmpty()) {
            throw ApiException.badRequest("sources not found in this project: " + unknown);
        }
    }

    private void checkDocuments(UUID projectId, Map<String, Object> input) {
        Set<String> raw = new LinkedHashSet<>();
        if (input.get("document_ids") instanceof List<?> list) {
            list.forEach(o -> raw.add(String.valueOf(o)));
        }
        if (input.get("document_id") instanceof String s) {
            raw.add(s);
        }
        if (raw.isEmpty()) {
            return;
        }
        List<UUID> ids = new ArrayList<>();
        for (String s : raw) {
            try {
                ids.add(UUID.fromString(s));
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("document id is not a UUID: " + s);
            }
        }
        Map<UUID, String> statuses = documents.statuses(projectId, ids);
        List<UUID> unknown = ids.stream().filter(i -> !statuses.containsKey(i)).toList();
        if (!unknown.isEmpty()) {
            throw ApiException.badRequest("documents not found in this project: " + unknown);
        }
        List<UUID> notReady = ids.stream().filter(i -> !DocumentQueries.USABLE.contains(statuses.get(i))).toList();
        if (!notReady.isEmpty()) {
            throw ApiException.conflict(ExecutionErrorCodes.PREREQUISITE_MISSING,
                    "documents are not ready yet: " + notReady);
        }
    }

    // ---- reads ------------------------------------------------------------------------------------------------

    @Transactional(readOnly = true)
    public Details get(UUID userId, UUID executionId) {
        Execution e = visible(userId, executionId);
        return new Details(e, executions.output(e.id()));
    }

    /** Execution history of a project (Ch.20.7), newest first. */
    @Transactional(readOnly = true)
    public Page<Execution> list(UUID userId, UUID projectId, String agentId, String status, UUID conversationId,
                                String cursor, Integer limit) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        ExecutionStatus s = null;
        if (status != null && !status.isBlank()) {
            try {
                s = ExecutionStatus.valueOf(status);
            } catch (IllegalArgumentException e) {
                throw ApiException.badRequest("unknown status: " + status);
            }
        }
        int size = Page.limit(limit);
        List<Execution> rows = executions.list(projectId, blankToNull(agentId), s, conversationId,
                Cursor.decode(cursor), size);
        if (rows.size() <= size) {
            return new Page<>(rows, null);
        }
        List<Execution> page = rows.subList(0, size);
        Execution last = page.getLast();
        return new Page<>(page, new Cursor(last.createdAt(), last.id()).encode());
    }

    /** For the SSE stream: the execution if the user may still see it (re-checked periodically, Ch.20.12). */
    @Transactional(readOnly = true)
    public Execution requireVisible(UUID userId, UUID executionId) {
        return visible(userId, executionId);
    }

    /** Takes an SSE slot for the user; 429 TOO_MANY_STREAMS when all are open (Ch.20.7). */
    public void openStream(UUID userId) {
        if (!redis.acquireStreamSlot(userId, limits.maxStreamsPerUser())) {
            throw new ApiException(429, ExecutionErrorCodes.TOO_MANY_STREAMS, "Too many open event streams");
        }
    }

    public void closeStream(UUID userId) {
        redis.releaseStreamSlot(userId);
    }

    // ---- commands ---------------------------------------------------------------------------------------------

    /**
     * CREATED, QUEUED and WAITING_FOR_USER cancel at once; RUNNING records the request and the worker stops at the
     * next node boundary (Ch.13.3).
     */
    @Transactional
    public Execution cancel(UUID userId, UUID executionId) {
        Execution seen = visible(userId, executionId);
        access.require(userId, seen.projectId(), ProjectRole.EDITOR);
        Execution e = executions.lock(executionId).orElseThrow();
        if (e.status().terminal()) {
            throw ApiException.conflict(ExecutionErrorCodes.ALREADY_FINISHED, "The execution has already finished");
        }
        if (e.status() == ExecutionStatus.RUNNING) {
            executions.requestCancel(e.id());
            redis.setCancelFlag(e.id());
        } else {
            lifecycle.cancel(e);
        }
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), e.projectId(), "execution.cancel",
                "execution", e.id().toString(), Outcome.ALLOWED, Map.of("from", e.status().name()), null));
        return executions.find(e.id()).orElseThrow();
    }

    /** Answers the pending question: WAITING_FOR_USER -> QUEUED (Ch.13.2), by the requester or a project editor. */
    @Transactional
    public Execution answer(UUID userId, UUID executionId, String answer) {
        Execution seen = visible(userId, executionId);
        ProjectRole role = access.requireActive(userId, seen.projectId(), ProjectRole.VIEWER);
        if (!role.atLeast(ProjectRole.EDITOR) && !seen.requestedBy().equals(userId)) {
            throw new ApiException(403, ErrorCodes.INSUFFICIENT_ROLE, "Requires role EDITOR");
        }
        String text = answer == null ? "" : answer.strip();
        if (text.isEmpty() || text.length() > ANSWER_MAX) {
            throw ApiException.badRequest("answer must be 1-" + ANSWER_MAX + " characters");
        }
        Execution e = executions.lock(executionId).orElseThrow();
        if (e.status() != ExecutionStatus.WAITING_FOR_USER) {
            throw ApiException.conflict(ExecutionErrorCodes.NOT_WAITING, "The execution is not waiting for an answer");
        }
        executions.answer(e.id(), Map.of("answer", text, "answeredBy", userId.toString()),
                limits.executionDeadline());
        lifecycle.enqueueRun(e.id(), Duration.ZERO);
        lifecycle.status(e.id(), ExecutionStatus.QUEUED, Map.of("answered", true));
        return executions.find(e.id()).orElseThrow();
    }

    /** Approve or revoke reuse of a COMPLETED output by other agents (Ch.15.4, Ch.20.7). */
    @Transactional
    public String decideReuse(UUID userId, UUID executionId, String decision) {
        Execution seen = visible(userId, executionId);
        access.requireActive(userId, seen.projectId(), ProjectRole.EDITOR);
        String status = switch (decision == null ? "" : decision) {
            case "APPROVE" -> "APPROVED";
            case "REVOKE" -> "REVOKED";
            default -> throw ApiException.badRequest("decision must be APPROVE or REVOKE");
        };
        Execution e = executions.lock(executionId).orElseThrow();
        if (e.status() != ExecutionStatus.COMPLETED || executions.output(e.id()).isEmpty()) {
            throw ApiException.conflict(ExecutionErrorCodes.NOT_COMPLETED, "Only a completed output can be reused");
        }
        executions.setReuse(e.id(), status, userId);
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), e.projectId(), "output.reuse",
                "execution", e.id().toString(), Outcome.ALLOWED, Map.of("decision", status), null));
        return status;
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    /** The execution if the user can view its project; 404 otherwise (never reveals other projects' runs). */
    private Execution visible(UUID userId, UUID executionId) {
        Execution e = executions.find(executionId)
                .orElseThrow(() -> ApiException.notFound("Execution not found"));
        try {
            access.require(userId, e.projectId(), ProjectRole.VIEWER);
        } catch (ApiException ex) {
            if (ex.status() == 404) {
                throw ApiException.notFound("Execution not found");
            }
            throw ex;
        }
        return e;
    }

    private static void requireKey(String key) {
        if (key == null || key.isBlank()) {
            throw new ApiException(400, ExecutionErrorCodes.IDEMPOTENCY_KEY_REQUIRED,
                    "The Idempotency-Key header is required");
        }
        if (key.length() < 8 || key.length() > 100) {
            throw ApiException.badRequest("Idempotency-Key must be 8-100 characters");
        }
    }

    private static Accepted accepted(UUID id, ExecutionStatus status, UUID resumedFrom) {
        return new Accepted(id, status, "/api/v1/executions/" + id + "/events", resumedFrom);
    }

    /** Key order must not change the request hash: {@code {"a":1,"b":2}} and {@code {"b":2,"a":1}} are one request. */
    @SuppressWarnings("unchecked")
    private static Object sorted(Object o) {
        if (o instanceof Map<?, ?> m) {
            Map<String, Object> out = new TreeMap<>();
            m.forEach((k, v) -> out.put(String.valueOf(k), sorted(v)));
            return out;
        }
        if (o instanceof List<?> l) {
            return l.stream().map(ExecutionService::sorted).toList();
        }
        return o;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s;
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256")
                    .digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
