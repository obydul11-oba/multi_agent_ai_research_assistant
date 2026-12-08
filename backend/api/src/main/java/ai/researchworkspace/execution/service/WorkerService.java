package ai.researchworkspace.execution.service;

import ai.researchworkspace.agent.domain.AgentRuntimeVersion;
import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.conversation.domain.Message;
import ai.researchworkspace.conversation.service.ConversationService;
import ai.researchworkspace.data.service.DataFileService;
import ai.researchworkspace.execution.domain.Attempt;
import ai.researchworkspace.execution.domain.Execution;
import ai.researchworkspace.execution.domain.ExecutionErrorCodes;
import ai.researchworkspace.execution.domain.ExecutionEvent;
import ai.researchworkspace.execution.domain.ExecutionLimits;
import ai.researchworkspace.execution.domain.ExecutionStatus;
import ai.researchworkspace.execution.domain.RetryPolicy;
import ai.researchworkspace.execution.domain.RetryPolicy.ErrorClass;
import ai.researchworkspace.execution.repository.ExecutionRepository;
import ai.researchworkspace.execution.domain.WorkerReports.ToolLog;
import ai.researchworkspace.execution.domain.WorkerReports.Usage;
import ai.researchworkspace.execution.service.GrantTokens.Grant;
import ai.researchworkspace.knowledge.domain.DiscoveredSource;
import ai.researchworkspace.knowledge.domain.DocumentAvailability;
import ai.researchworkspace.knowledge.domain.Evidence;
import ai.researchworkspace.knowledge.domain.Passage;
import ai.researchworkspace.knowledge.domain.ProposedFinding;
import ai.researchworkspace.knowledge.domain.ProposedFinding.ProposedEvidence;
import ai.researchworkspace.knowledge.service.FindingRecorder;
import ai.researchworkspace.knowledge.service.KnowledgeQueries;
import ai.researchworkspace.knowledge.service.SourceRecorder;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Execution Manager, worker side: the Python → Java callbacks of blueprint Ch.19.4. The attempt number is a fencing
 * token: callbacks for an attempt that is no longer RUNNING get 409 ATTEMPT_SUPERSEDED, except that re-delivering the
 * result of an attempt that already ended is idempotent (Ch.13.3).
 */
@Service
public class WorkerService {
    public static final int MAX_EVENT_BYTES = 8_192;
    public static final int MAX_BATCH = 100;
    public static final int QUESTION_MAX = 4_000;
    /** Grants stay valid this long past the attempt deadline, so a late result can still be delivered (Ch.19.7). */
    static final Duration GRANT_SLACK = Duration.ofMinutes(15);

    /** Claim response (Ch.19.5): the ExecutionSpec, the grant, and the user's answer when resuming from a question. */
    public record Claim(String userAnswer, String grantToken, Map<String, Object> spec, UUID resumeCheckpointOf) {}

    public record Heartbeat(boolean cancelRequested, Instant leaseExpiresAt) {}

    /** Final or suspended outcome of an attempt (Ch.19.5 result body). */
    public record Result(String status, Map<String, Object> output, Map<String, Object> question,
                         List<String> validationNotes, Map<String, Object> contextManifest, String errorClass,
                         String errorCode, String errorMessage, Integer retryAfterSeconds,
                         List<EvidenceCheck> evidenceChecks, List<SourceCheck> sourceChecks) {}

    /** The runtime's entailment verdict for one evidence item of one claim (Ch.24.3, Ch.24.4). */
    public record EvidenceCheck(int claimIndex, int evidenceIndex, String verdict, Map<String, Object> verifier) {}

    /** The platform's verification of candidate {@code candidateIndex} of a discovery output (Ch.24.4). */
    public record SourceCheck(int candidateIndex, String status, String registry, List<String> mismatches,
                              Instant checkedAt) {}

    /** Passages for a worker search, and the selected documents that could not be searched (Ch.8.2). */
    public record SearchResult(List<Passage> passages, List<DocumentAvailability> omittedDocuments) {}

    private final ExecutionRepository executions;
    private final ExecutionLifecycle lifecycle;
    private final ExecutionEvents events;
    private final GrantTokens grants;
    private final AgentCatalogService agents;
    private final ConversationService conversations;
    private final KnowledgeQueries knowledge;
    private final FindingRecorder findings;
    private final SourceRecorder sources;
    private final HandoffService handoffs;
    private final SchemaValidator schemas;
    private final ExecutionLimits limits;
    private final Clock clock;
    private final JsonMapper json;

    private final DataFileService dataFiles;

    public WorkerService(ExecutionRepository executions, ExecutionLifecycle lifecycle, ExecutionEvents events,
                         GrantTokens grants, AgentCatalogService agents, ConversationService conversations,
                         KnowledgeQueries knowledge, FindingRecorder findings, SourceRecorder sources,
                         HandoffService handoffs, SchemaValidator schemas, ExecutionLimits limits, Clock clock,
                         JsonMapper json, DataFileService dataFiles) {
        this.dataFiles = dataFiles;
        this.executions = executions;
        this.lifecycle = lifecycle;
        this.events = events;
        this.grants = grants;
        this.agents = agents;
        this.conversations = conversations;
        this.knowledge = knowledge;
        this.findings = findings;
        this.sources = sources;
        this.handoffs = handoffs;
        this.schemas = schemas;
        this.limits = limits;
        this.clock = clock;
        this.json = json;
    }

    // ---- claim ------------------------------------------------------------------------------------------------

    /**
     * Creates a RUNNING attempt with a lease and returns the spec (Ch.13.2 guard: no RUNNING attempt, not
     * cancel-requested, deadline not passed). 409 means "finished, cancelled or owned elsewhere: acknowledge and drop".
     */
    @Transactional(noRollbackFor = ApiException.class)
    public Claim claim(UUID executionId, String workerId) {
        if (workerId == null || workerId.isBlank() || workerId.length() > 100) {
            throw ApiException.badRequest("workerId must be 1-100 characters");
        }
        Execution e = executions.lock(executionId).orElseThrow(() -> ApiException.notFound("Execution not found"));
        if (e.status() == ExecutionStatus.CREATED) {
            lifecycle.queued(e.id());   // the relay published but had not yet marked it QUEUED (Ch.19.3)
            e = executions.lock(executionId).orElseThrow();
        }
        if (e.status() != ExecutionStatus.QUEUED) {
            throw notClaimable("execution is " + e.status());
        }
        if (e.cancelRequested()) {
            lifecycle.cancel(e);
            throw notClaimable("execution was cancelled");
        }
        Instant now = clock.instant();
        if (e.deadlineAt() != null && e.deadlineAt().isBefore(now)) {
            lifecycle.fail(e, List.of(ExecutionStatus.QUEUED), ExecutionErrorCodes.DEADLINE_EXCEEDED,
                    "The execution deadline passed before a worker started it");
            throw notClaimable("deadline passed");
        }
        if (executions.hasRunningAttempt(e.id())) {
            throw notClaimable("another attempt is running");
        }
        AgentRuntimeVersion version = agents.runtimeVersion(e.agentVersionId());
        int attemptNo = executions.nextAttemptNo(e.id());
        executions.insertAttempt(e.id(), attemptNo, workerId.strip(), limits.lease());
        executions.markRunning(e.id());
        lifecycle.status(e.id(), ExecutionStatus.RUNNING, Map.of("attemptNo", attemptNo));

        Instant attemptDeadline = now.plusSeconds(version.timeoutSeconds());
        if (e.deadlineAt() != null && e.deadlineAt().isBefore(attemptDeadline)) {
            attemptDeadline = e.deadlineAt();
        }
        Map<String, Integer> tools = agents.effectiveTools(version.tools());
        Map<String, Object> spec = new LinkedHashMap<>();
        spec.put("execution_id", e.id().toString());
        spec.put("attempt_no", attemptNo);
        spec.put("project_id", e.projectId().toString());
        spec.put("agent_id", e.agentId());
        spec.put("agent_version", version.version());
        spec.put("manifest_sha256", version.manifestSha256());
        spec.put("input", e.input());
        spec.put("granted_tools", tools);
        spec.put("token_budget", version.tokenBudget());
        spec.put("deadline_epoch_s", attemptDeadline.getEpochSecond());
        String token = grants.issue(e.id(), attemptNo, e.projectId(), tools, attemptDeadline.plus(GRANT_SLACK));
        String answer = e.userResponse() == null ? null : (String) e.userResponse().get("answer");
        return new Claim(answer, token, spec, resumeSource(e, attemptNo));
    }

    /**
     * On the first attempt of a resumed run, the worker may copy the source's checkpoint thread if the agent version
     * and input are unchanged (Ch.13.3); otherwise the run starts fresh.
     */
    private UUID resumeSource(Execution e, int attemptNo) {
        if (e.resumedFromId() == null || attemptNo != 1) {
            return null;
        }
        return executions.find(e.resumedFromId())
                .filter(s -> s.agentVersionId().equals(e.agentVersionId()) && Objects.equals(s.input(), e.input()))
                .map(Execution::id).orElse(null);
    }

    // ---- authorised retrieval ---------------------------------------------------------------------------------

    public static final int MAX_QUERIES = 5;
    public static final int MAX_QUERY_CHARS = 1_000;
    public static final int MAX_PASSAGES = 50;
    public static final int EMBEDDING_DIMENSIONS = 1_024;

    /**
     * {@code POST /internal/v1/executions/{id}/knowledge/search} (Ch.19.4 "Authorised retrieval"): the project comes
     * from the grant and, when the execution's input names documents, only those documents are searched; the worker
     * cannot widen either. The grant's attempt must still be running.
     */
    @Transactional(readOnly = true)
    public SearchResult searchKnowledge(String grantToken, UUID executionId, List<String> queries, Integer limit,
                                        List<List<Double>> embeddings, String embeddingModel,
                                        List<UUID> documentIds, List<String> chunkTypes) {
        Grant g = grants.verifyExecution(grantToken, executionId);
        Execution e = executions.find(executionId).orElseThrow(() -> ApiException.notFound("Execution not found"));
        if (!e.projectId().equals(g.projectId())) {
            throw new ApiException(403, ExecutionErrorCodes.GRANT_INVALID, "grant project mismatch");
        }
        requireRunning(executionId, g.attemptNo());
        if (queries == null || queries.isEmpty() || queries.size() > MAX_QUERIES
                || queries.stream().anyMatch(q -> q == null || q.isBlank() || q.length() > MAX_QUERY_CHARS)) {
            throw ApiException.badRequest("queries must hold 1-" + MAX_QUERIES + " non-blank strings of at most "
                    + MAX_QUERY_CHARS + " characters");
        }
        int n = limit == null ? 20 : limit;
        if (n < 1 || n > MAX_PASSAGES) {
            throw ApiException.badRequest("limit must be 1-" + MAX_PASSAGES);
        }
        if (embeddings != null) {
            if (embeddings.size() != queries.size() || embeddingModel == null || embeddingModel.isBlank()
                    || embeddings.stream().anyMatch(v -> v == null || v.size() != EMBEDDING_DIMENSIONS)) {
                throw ApiException.badRequest("embeddings need one " + EMBEDDING_DIMENSIONS
                        + "-dimension vector per query and an embeddingModel");
            }
        }
        if (chunkTypes != null && (chunkTypes.isEmpty() || !CHUNK_TYPES.containsAll(chunkTypes))) {
            throw ApiException.badRequest("chunkTypes must be a non-empty subset of " + CHUNK_TYPES);
        }
        Set<UUID> scope = documentScope(e.input());
        if (documentIds != null) {
            if (documentIds.isEmpty() || documentIds.size() > MAX_PASSAGES || documentIds.contains(null)) {
                throw ApiException.badRequest("documentIds must hold 1-" + MAX_PASSAGES + " ids");
            }
            if (scope != null && !scope.containsAll(documentIds)) {
                throw new ApiException(403, ExecutionErrorCodes.GRANT_INVALID,
                        "documentIds must stay inside the execution's selected documents");
            }
            scope = new LinkedHashSet<>(documentIds);
        }
        List<Passage> passages = knowledge.search(g.projectId(), scope, chunkTypes, queries, embeddings,
                embeddingModel, n);
        return new SearchResult(passages, scope == null ? List.of() : knowledge.unavailableDocuments(g.projectId(),
                scope));
    }

    static final Set<String> CHUNK_TYPES = Set.of("TEXT", "TABLE", "ABSTRACT", "CAPTION", "REFERENCE");
    /** pdf_reader reads at most this many pages at once (Ch.16.2); a read returns at most MAX_CHUNKS chunks. */
    public static final int MAX_PAGES = 10;
    public static final int MAX_CHUNKS = 200;

    /** A document's title and chunks for the runtime's document tools. */
    public record DocumentRead(UUID documentId, String title, List<Passage> chunks) {}

    /**
     * {@code GET /internal/v1/executions/{id}/documents/{documentId}/chunks} (backs pdf_reader and
     * pdf_table_extractor, gap of Ch.16.2): the document must belong to the grant's project, be in the execution's
     * selection when it has one, and be readable; the attempt must be running. A page range is at most
     * {@value #MAX_PAGES} pages.
     */
    @Transactional(readOnly = true)
    public DocumentRead readDocument(String grantToken, UUID executionId, UUID documentId, Integer pageFrom,
                                     Integer pageTo, List<String> chunkTypes) {
        Grant g = grants.verifyExecution(grantToken, executionId);
        Execution e = executions.find(executionId).orElseThrow(() -> ApiException.notFound("Execution not found"));
        if (!e.projectId().equals(g.projectId())) {
            throw new ApiException(403, ExecutionErrorCodes.GRANT_INVALID, "grant project mismatch");
        }
        requireRunning(executionId, g.attemptNo());
        if ((pageFrom != null && pageFrom < 1) || (pageTo != null && pageTo < 1)
                || (pageFrom != null && pageTo != null && (pageTo < pageFrom || pageTo - pageFrom >= MAX_PAGES))) {
            throw ApiException.badRequest("pages must be ascending, from 1, and span at most " + MAX_PAGES);
        }
        List<String> types = chunkTypes == null || chunkTypes.isEmpty() ? List.copyOf(CHUNK_TYPES) : chunkTypes;
        if (!CHUNK_TYPES.containsAll(types)) {
            throw ApiException.badRequest("types must be a subset of " + CHUNK_TYPES);
        }
        Set<UUID> scope = documentScope(e.input());
        if (scope != null && !scope.contains(documentId)) {
            throw new ApiException(403, ExecutionErrorCodes.GRANT_INVALID,
                    "the document is not among the execution's selected documents");
        }
        List<DocumentAvailability> unavailable = knowledge.unavailableDocuments(g.projectId(), List.of(documentId));
        if (!unavailable.isEmpty()) {
            throw new ApiException(404, ExecutionErrorCodes.DOCUMENT_NOT_READABLE,
                    "The document cannot be read (" + unavailable.getFirst().status() + ")");
        }
        List<Passage> chunks = knowledge.documentChunks(g.projectId(), documentId, pageFrom, pageTo, types,
                MAX_CHUNKS);
        String title = chunks.isEmpty() ? null : chunks.getFirst().title();
        return new DocumentRead(documentId, title, chunks);
    }

    /**
     * The execution's data file (its input's {@code data_file_id}) with profile and text; backs the statistics and
     * chart tools (FR-18, D86). Any other file of the project is refused, as for documents outside the selection.
     */
    public DataFileService.Content readDataFile(String grantToken, UUID executionId, UUID dataFileId) {
        Grant g = grants.verifyExecution(grantToken, executionId);
        Execution e = executions.find(executionId).orElseThrow(() -> ApiException.notFound("Execution not found"));
        if (!e.projectId().equals(g.projectId())) {
            throw new ApiException(403, ExecutionErrorCodes.GRANT_INVALID, "grant project mismatch");
        }
        requireRunning(executionId, g.attemptNo());
        Object named = e.input() == null ? null : e.input().get("data_file_id");
        if (!dataFileId.toString().equals(named)) {
            throw new ApiException(403, ExecutionErrorCodes.GRANT_INVALID,
                    "the data file is not the execution's selected data file");
        }
        return dataFiles.readForExecution(g.projectId(), dataFileId);
    }

    /** Documents named by the execution input ({@code document_ids} / {@code document_id}), or null for all. */
    static Set<UUID> documentScope(Map<String, Object> input) {
        Set<UUID> ids = new LinkedHashSet<>();
        if (input != null && input.get("document_ids") instanceof List<?> list) {
            list.forEach(o -> ids.add(UUID.fromString(String.valueOf(o))));
        }
        if (input != null && input.get("document_id") instanceof String s) {
            ids.add(UUID.fromString(s));
        }
        return ids.isEmpty() ? null : ids;
    }

    // ---- attempt-scoped callbacks -----------------------------------------------------------------------------

    /** Renews the lease and reports whether cancellation was requested (Ch.13.3, Ch.19.4). */
    @Transactional
    public Heartbeat heartbeat(String grantToken, UUID executionId, int attemptNo) {
        Grant g = grant(grantToken, executionId, attemptNo);
        Instant lease = executions.renewLease(executionId, attemptNo, limits.lease())
                .orElseThrow(WorkerService::superseded);
        Execution e = executions.find(g.executionId()).orElseThrow();
        return new Heartbeat(e.cancelRequested(), lease);
    }

    /** Progress event from the worker: a named stage or a tool start/finish (name and outcome only, Ch.20.12). */
    @Transactional
    public int event(String grantToken, UUID executionId, int attemptNo, String type, Map<String, Object> data) {
        grant(grantToken, executionId, attemptNo);
        if (!ExecutionEvent.WORKER_TYPES.contains(type)) {
            throw ApiException.badRequest("type must be one of " + ExecutionEvent.WORKER_TYPES);
        }
        Map<String, Object> payload = data == null ? Map.of() : data;
        if (ExecutionEvent.TOOL.equals(type)) {
            payload = toolEvent(payload);   // name and outcome only (Ch.20.12)
        }
        if (json.writeValueAsBytes(payload).length > MAX_EVENT_BYTES) {
            throw ApiException.badRequest("event data is larger than " + MAX_EVENT_BYTES + " bytes");
        }
        executions.lock(executionId).orElseThrow();
        requireRunning(executionId, attemptNo);
        return events.append(executionId, type, payload);
    }

    private static Map<String, Object> toolEvent(Map<String, Object> data) {
        Map<String, Object> kept = new LinkedHashMap<>();
        for (String k : List.of("tool", "outcome")) {
            if (data.get(k) instanceof String v && !v.isBlank()) {
                kept.put(k, v.length() > 100 ? v.substring(0, 100) : v);
            }
        }
        if (!kept.containsKey("tool")) {
            throw ApiException.badRequest("an execution.tool event needs the tool's name");
        }
        return kept;
    }

    /** Tool log batch (Ch.16.5); idempotent per call id. Only tools in the grant may appear. */
    @Transactional
    public void toolLogs(String grantToken, UUID executionId, int attemptNo, List<ToolLog> logs) {
        Grant g = grant(grantToken, executionId, attemptNo);
        batch(logs);
        requireAttempt(executionId, attemptNo);
        for (ToolLog l : logs) {
            if (!g.tools().containsKey(l.toolId())) {
                throw ApiException.badRequest("tool not granted to this attempt: " + l.toolId());
            }
        }
        executions.insertToolLogs(executionId, attemptNo, logs);
    }

    /** Token usage batch, charged to the user who started the execution (cost cap, Ch.26). */
    @Transactional
    public void usage(String grantToken, UUID executionId, int attemptNo, List<Usage> usage) {
        grant(grantToken, executionId, attemptNo);
        batch(usage);
        requireAttempt(executionId, attemptNo);
        Execution e = executions.find(executionId).orElseThrow();
        executions.insertUsage(executionId, e.requestedBy(), usage);
    }

    /**
     * Final or suspended outcome (Ch.13.1 steps 12-15, Ch.11.11 "Result persistence"). The output is re-validated
     * against the stored schema and every cited chunk must belong to the project; an invalid output counts as an
     * OUTPUT error (one retry). Returns the execution status afterwards.
     */
    @Transactional
    public ExecutionStatus result(String grantToken, UUID executionId, int attemptNo, Result r) {
        Grant g = grant(grantToken, executionId, attemptNo);
        Execution e = executions.lock(executionId).orElseThrow(() -> ApiException.notFound("Execution not found"));
        Attempt a = executions.attempt(executionId, attemptNo).orElseThrow(() -> ApiException.notFound("No such attempt"));
        if (a.status() != Attempt.Status.RUNNING) {
            if (a.status() == Attempt.Status.ABANDONED) {
                throw superseded();
            }
            return e.status();   // the same result delivered twice
        }
        if (e.status() != ExecutionStatus.RUNNING) {
            throw superseded();
        }
        String status = r.status() == null ? "" : r.status();
        return switch (status) {
            case "COMPLETED" -> completed(e, g, attemptNo, r);
            case "WAITING_FOR_USER" -> waiting(e, attemptNo, r);
            case "CANCELLED" -> {
                executions.finishAttempt(e.id(), attemptNo, Attempt.Status.CANCELLED, null, "CANCELLED", null);
                lifecycle.cancel(e);
                yield ExecutionStatus.CANCELLED;
            }
            case "FAILED" -> {
                ErrorClass cls = RetryPolicy.parse(r.errorClass());
                String code = r.errorCode() == null ? "UNSPECIFIED" : r.errorCode();
                executions.finishAttempt(e.id(), attemptNo, Attempt.Status.FAILED, cls.name(), code,
                        r.errorMessage() == null ? null : Map.of("message", r.errorMessage()));
                Duration retryAfter = r.retryAfterSeconds() == null ? null : Duration.ofSeconds(r.retryAfterSeconds());
                yield lifecycle.afterFailedAttempt(e, cls, code, readable(r.errorMessage(), code), retryAfter,
                        cls == ErrorClass.OUTPUT);
            }
            default -> throw ApiException.badRequest(
                    "status must be COMPLETED, WAITING_FOR_USER, FAILED or CANCELLED");
        };
    }

    private ExecutionStatus completed(Execution e, Grant g, int attemptNo, Result r) {
        AgentRuntimeVersion version = agents.runtimeVersion(e.agentVersionId());
        Map<String, Object> output = r.output() == null ? Map.of() : r.output();
        List<String> problems = new ArrayList<>(
                schemas.validate(version.versionId() + ":output", version.outputSchema(), output));
        if (problems.isEmpty()) {
            Set<UUID> cited = citedChunks(output, problems);
            Set<UUID> known = knowledge.chunksInProject(g.projectId(), cited);
            cited.stream().filter(c -> !known.contains(c))
                    .forEach(c -> problems.add("evidence cites a chunk outside this project: " + c));
        }
        if (!problems.isEmpty()) {
            executions.finishAttempt(e.id(), attemptNo, Attempt.Status.FAILED, ErrorClass.OUTPUT.name(),
                    ExecutionErrorCodes.OUTPUT_INVALID, Map.of("problems", problems));
            return lifecycle.afterFailedAttempt(e, ErrorClass.OUTPUT, ExecutionErrorCodes.OUTPUT_INVALID,
                    "The agent's output did not pass validation", null, true);
        }
        Map<String, Object> report = new LinkedHashMap<>();
        report.put("valid", true);
        report.put("notes", r.validationNotes() == null ? List.of() : r.validationNotes());
        report.put("attemptNo", attemptNo);
        UUID outputId = executions.insertOutput(e.projectId(), e.id(), version.outputSchemaId(), output,
                OutputRenderer.markdown(output, knowledge.documentTitles(e.projectId(),
                        OutputRenderer.documentIds(output))), report);
        executions.finishAttempt(e.id(), attemptNo, Attempt.Status.SUCCEEDED, null, null, null);
        if (e.cancelRequested()) {
            // Stored and viewable, but CANCELLED, so it cannot be approved for reuse (Ch.13.3).
            lifecycle.cancel(e);
            return ExecutionStatus.CANCELLED;
        }
        List<UUID> findingIds = findings.recordProposed(e.projectId(), e.id(),
                proposed(output, r.evidenceChecks(), version.findingCategory()));
        SourceRecorder.Recorded recorded = sources.recordDiscovered(e.projectId(), e.id(),
                discovered(output, r.sourceChecks()));
        List<UUID> handoffIds = handoffs.propose(e, proposals(output));
        executions.complete(e.id(), r.contextManifest());
        String summary = output.get("summary") instanceof String s && !s.isBlank() ? s : "The run completed.";
        conversations.appendFromExecution(e.projectId(), e.conversationId(), Message.AuthorType.AGENT, summary, e.id());
        lifecycle.status(e.id(), ExecutionStatus.COMPLETED, Map.of("outputId", outputId.toString(),
                "findingCount", findingIds.size(), "sourceCount", recorded.sourceIds().size(),
                "handoffCount", handoffIds.size()));
        return ExecutionStatus.COMPLETED;
    }

    /** The output's {@code handoffs} (Ch.14.3); the schema already checked their shape. */
    @SuppressWarnings("unchecked")
    static List<HandoffService.Proposal> proposals(Map<String, Object> output) {
        if (!(output.get("handoffs") instanceof List<?> list)) {
            return List.of();
        }
        List<HandoffService.Proposal> out = new ArrayList<>();
        for (Object o : list) {
            if (o instanceof Map<?, ?> m) {
                Object input = m.get("proposed_input");
                out.add(new HandoffService.Proposal(m.get("needed_capability") instanceof String c ? c : null,
                        m.get("reason") instanceof String r ? r : null,
                        input instanceof Map<?, ?> in ? (Map<String, Object>) in : Map.of()));
            }
        }
        return out;
    }

    private ExecutionStatus waiting(Execution e, int attemptNo, Result r) {
        Object q = r.question() == null ? null : r.question().get("question");
        String question = q == null ? "" : q.toString().strip();
        if (question.isEmpty() || question.length() > QUESTION_MAX) {
            throw ApiException.badRequest("question.question must be 1-" + QUESTION_MAX + " characters");
        }
        if (e.cancelRequested()) {
            executions.finishAttempt(e.id(), attemptNo, Attempt.Status.CANCELLED, null, "CANCELLED", null);
            lifecycle.cancel(e);
            return ExecutionStatus.CANCELLED;
        }
        executions.finishAttempt(e.id(), attemptNo, Attempt.Status.SUSPENDED, null, null, null);
        executions.markWaiting(e.id(), Map.of("question", question), limits.waitForUser());
        events.append(e.id(), ExecutionEvent.QUESTION, Map.of("question", question));
        lifecycle.status(e.id(), ExecutionStatus.WAITING_FOR_USER, Map.of());
        return ExecutionStatus.WAITING_FOR_USER;
    }

    /**
     * The output's claims as PROPOSED findings (Ch.13.1 step 13). The verdict of each evidence item comes from the
     * runtime's checks; an item without one is UNCHECKED. The category is the agent's task type (gap: claims carry no
     * category). The Knowledge Hub re-locates quotes and applies Ch.24.2 itself.
     */
    static List<ProposedFinding> proposed(Map<String, Object> output, List<EvidenceCheck> checks, String category) {
        Map<String, EvidenceCheck> byPosition = new LinkedHashMap<>();
        if (checks != null) {
            checks.stream().filter(Objects::nonNull)
                    .forEach(c -> byPosition.put(c.claimIndex() + ":" + c.evidenceIndex(), c));
        }
        List<ProposedFinding> out = new ArrayList<>();
        if (!(output.get("claims") instanceof List<?> claims)) {
            return out;
        }
        for (int i = 0; i < claims.size(); i++) {
            if (!(claims.get(i) instanceof Map<?, ?> claim) || !(claim.get("statement") instanceof String statement)
                    || !(claim.get("finding_type") instanceof String type)) {
                continue;
            }
            List<ProposedEvidence> evidence = new ArrayList<>();
            if (claim.get("evidence") instanceof List<?> refs) {
                for (int j = 0; j < refs.size(); j++) {
                    if (refs.get(j) instanceof Map<?, ?> ref && ref.get("chunk_id") != null) {
                        EvidenceCheck c = byPosition.get(i + ":" + j);
                        evidence.add(new ProposedEvidence(UUID.fromString(ref.get("chunk_id").toString()),
                                ref.get("quote") == null ? null : ref.get("quote").toString(),
                                c == null ? Evidence.UNCHECKED : c.verdict(), c == null ? null : c.verifier()));
                    }
                }
            }
            out.add(new ProposedFinding(type, category, statement, Map.of("claimIndex", i), evidence));
        }
        return out;
    }

    /** The output's candidate sources (Ch.12.3) with the runtime's verification of each; unchecked are UNVERIFIED. */
    static List<DiscoveredSource> discovered(Map<String, Object> output, List<SourceCheck> checks) {
        List<DiscoveredSource> out = new ArrayList<>();
        if (!(output.get("candidates") instanceof List<?> candidates)) {
            return out;
        }
        Map<Integer, SourceCheck> byIndex = new LinkedHashMap<>();
        if (checks != null) {
            checks.stream().filter(Objects::nonNull).forEach(c -> byIndex.put(c.candidateIndex(), c));
        }
        for (int i = 0; i < candidates.size(); i++) {
            if (!(candidates.get(i) instanceof Map<?, ?> c)) {
                continue;
            }
            SourceCheck check = byIndex.get(i);
            List<String> authors = c.get("authors") instanceof List<?> l
                    ? l.stream().filter(String.class::isInstance).map(String.class::cast).toList() : List.of();
            Map<String, String> ids = new LinkedHashMap<>();
            if (c.get("external_ids") instanceof Map<?, ?> m) {
                m.forEach((k, v) -> {
                    if (k != null && v != null) {
                        ids.put(k.toString(), v.toString());
                    }
                });
            }
            out.add(new DiscoveredSource(str(c.get("provider")), str(c.get("provider_record_id")),
                    str(c.get("title")), authors, c.get("year") instanceof Number n ? n.intValue() : null,
                    str(c.get("venue")), str(c.get("doi")), str(c.get("url")), str(c.get("abstract")), ids,
                    str(c.get("relevance_reason")), str(c.get("access_status")),
                    check == null ? "UNVERIFIED" : check.status(), check == null ? null : check.registry(),
                    check == null ? List.of() : check.mismatches(), check == null ? null : check.checkedAt()));
        }
        return out;
    }

    private static String str(Object o) {
        return o instanceof String s ? s : null;
    }

    /** Chunk ids cited as evidence by claims (AgentOutput.claims[].evidence[].chunk_id). */
    /** Chunk ids cited by claims, and by research gaps' supporting and counter quotes (Ch.12.5). */
    private static Set<UUID> citedChunks(Map<String, Object> output, List<String> problems) {
        Set<UUID> ids = new LinkedHashSet<>();
        if (output.get("claims") instanceof List<?> claims) {
            for (Object c : claims) {
                if (c instanceof Map<?, ?> claim) {
                    addRefs(claim.get("evidence"), ids, problems);
                }
            }
        }
        if (output.get("gaps") instanceof List<?> gaps) {
            for (Object g : gaps) {
                if (g instanceof Map<?, ?> gap) {
                    addRefs(gap.get("supporting"), ids, problems);
                    addRefs(gap.get("counter_evidence"), ids, problems);
                }
            }
        }
        return ids;
    }

    private static void addRefs(Object refs, Set<UUID> ids, List<String> problems) {
        if (refs instanceof List<?> list) {
            for (Object ev : list) {
                if (ev instanceof Map<?, ?> ref && ref.get("chunk_id") != null) {
                    try {
                        ids.add(UUID.fromString(ref.get("chunk_id").toString()));
                    } catch (IllegalArgumentException x) {
                        problems.add("evidence chunk_id is not a UUID: " + ref.get("chunk_id"));
                    }
                }
            }
        }
    }

    // ---- helpers ----------------------------------------------------------------------------------------------

    private Grant grant(String token, UUID executionId, int attemptNo) {
        Grant g = grants.verify(token, executionId, attemptNo);
        Execution e = executions.find(executionId).orElseThrow(() -> ApiException.notFound("Execution not found"));
        if (!e.projectId().equals(g.projectId())) {
            throw new ApiException(403, ExecutionErrorCodes.GRANT_INVALID, "grant project mismatch");
        }
        return g;
    }

    private void requireAttempt(UUID executionId, int attemptNo) {
        executions.attempt(executionId, attemptNo).orElseThrow(() -> ApiException.notFound("No such attempt"));
    }

    private void requireRunning(UUID executionId, int attemptNo) {
        Attempt a = executions.attempt(executionId, attemptNo)
                .orElseThrow(() -> ApiException.notFound("No such attempt"));
        if (a.status() != Attempt.Status.RUNNING) {
            throw superseded();
        }
    }

    private static void batch(List<?> items) {
        if (items == null || items.isEmpty() || items.size() > MAX_BATCH) {
            throw ApiException.badRequest("items must hold 1-" + MAX_BATCH + " entries");
        }
    }

    private static String readable(String message, String code) {
        if (message == null || message.isBlank()) {
            return code;
        }
        return message.length() > 500 ? message.substring(0, 500) : message;
    }

    private static ApiException notClaimable(String why) {
        return ApiException.conflict(ExecutionErrorCodes.NOT_CLAIMABLE, "Not claimable: " + why);
    }

    private static ApiException superseded() {
        return ApiException.conflict(ExecutionErrorCodes.ATTEMPT_SUPERSEDED, "This attempt is no longer current");
    }
}
