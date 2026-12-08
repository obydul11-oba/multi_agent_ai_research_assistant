package ai.researchworkspace.execution.web;

import ai.researchworkspace.execution.domain.ExecutionStatus;
import ai.researchworkspace.execution.domain.WorkerReports.ToolLog;
import ai.researchworkspace.execution.domain.WorkerReports.Usage;
import ai.researchworkspace.execution.service.WorkerService;
import ai.researchworkspace.conversation.domain.ConversationContext;
import ai.researchworkspace.conversation.domain.Message;
import ai.researchworkspace.execution.service.ExecutionContextService;
import ai.researchworkspace.execution.service.WorkerService.DocumentRead;
import ai.researchworkspace.execution.service.WorkerService.EvidenceCheck;
import ai.researchworkspace.execution.service.WorkerService.SourceCheck;
import ai.researchworkspace.execution.service.WorkerService.SearchResult;
import ai.researchworkspace.knowledge.domain.CitableSource;
import ai.researchworkspace.knowledge.domain.ContextFinding;
import ai.researchworkspace.knowledge.domain.DocumentAvailability;
import ai.researchworkspace.knowledge.domain.Passage;
import ai.researchworkspace.project.domain.ProjectHeader;
import ai.researchworkspace.execution.service.WorkerService.Claim;
import ai.researchworkspace.execution.service.WorkerService.Heartbeat;
import ai.researchworkspace.execution.service.WorkerService.Result;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Worker callbacks (blueprint Ch.19.4), Python → Java. The service token (issuer {@code agent-runtime}) is checked by
 * {@code InternalSecurityConfig}; every attempt-scoped call also needs the grant from the claim in
 * {@value #GRANT_HEADER}.
 */
@RestController
@RequestMapping("/internal/v1/executions/{executionId}")
class InternalExecutionController {
    static final String GRANT_HEADER = "X-Execution-Grant";

    record ClaimRequest(@NotBlank @Size(max = 100) String workerId) {}

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record ClaimResponse(String userAnswer, String grantToken, Map<String, Object> spec, UUID resumeCheckpointOf) {
        static ClaimResponse of(Claim c) {
            return new ClaimResponse(c.userAnswer(), c.grantToken(), c.spec(), c.resumeCheckpointOf());
        }
    }

    record HeartbeatResponse(boolean cancelRequested, Instant leaseExpiresAt) {
        static HeartbeatResponse of(Heartbeat h) {
            return new HeartbeatResponse(h.cancelRequested(), h.leaseExpiresAt());
        }
    }

    record EventRequest(@NotBlank String type, Map<String, Object> data) {}

    record EventResponse(int seq) {}

    record ToolLogItem(@NotBlank @Size(max = 200) String callId, @NotBlank String toolId,
                       @NotBlank @Pattern(regexp = "OK|DENIED|INVALID_INPUT|INVALID_OUTPUT|TIMEOUT|RATE_LIMITED|ERROR")
                       String outcome,
                       Map<String, Object> argsRedacted,
                       @Pattern(regexp = "[0-9a-f]{64}") String resultDigest,
                       Map<String, Object> resultSummary,
                       @NotNull @Min(0) Integer latencyMs,
                       @Min(0) Long costMicroUsd) {}

    record ToolLogBatch(@NotEmpty List<@Valid ToolLogItem> items) {}

    record UsageItem(@NotBlank @Size(max = 50) String purpose, @NotBlank @Size(max = 50) String provider,
                     @NotBlank @Size(max = 100) String model, @NotNull @Min(0) Integer inputTokens,
                     @Min(0) Integer cachedTokens, @NotNull @Min(0) Integer outputTokens,
                     @Min(0) Long costMicroUsd, @Min(0) Integer latencyMs) {}

    record UsageBatch(@NotEmpty List<@Valid UsageItem> items) {}

    record ResultRequest(@NotBlank String status, Map<String, Object> output, Map<String, Object> question,
                         List<String> validationNotes, Long tokens, Map<String, Object> contextManifest,
                         String errorClass, String errorCode, String errorMessage, Boolean retryable,
                         @Min(0) Integer retryAfterSeconds,
                         @Size(max = 2_000) List<@Valid EvidenceCheckItem> evidenceChecks,
                         @Size(max = 500) List<@Valid SourceCheckItem> sourceChecks) {}

    /** The platform's verification of candidate source {@code candidateIndex} of a discovery output (Ch.24.4). */
    record SourceCheckItem(@NotNull @Min(0) Integer candidateIndex,
                           @NotBlank @Pattern(regexp = "VERIFIED|MISMATCH|NOT_FOUND|RETRACTED|UNVERIFIED") String status,
                           @Size(max = 50) String registry, @Size(max = 10) List<@Size(max = 300) String> mismatches,
                           Instant checkedAt) {}

    /** Entailment verdict for evidence {@code evidenceIndex} of claim {@code claimIndex} (Ch.24.3). */
    record EvidenceCheckItem(@NotNull @Min(0) Integer claimIndex, @NotNull @Min(0) Integer evidenceIndex,
                             @NotBlank @Pattern(regexp = "SUPPORTS|PARTIAL|CONTRADICTS|NOT_ADDRESSED|UNCHECKED")
                             String verdict,
                             Map<String, Object> verifier) {}

    record ResultResponse(String status) {}

    record SearchRequest(@NotEmpty List<String> queries, Integer limit, List<List<Double>> embeddings,
                         String embeddingModel, List<UUID> documentIds, List<String> chunkTypes) {}

    /** Field names match the runtime's {@code Passage} model (snake_case, Ch.20.1). */
    record PassageView(String chunk_id, String document_id, int version_no, String title, int page_start,
                       int page_end, String section, String chunk_type, String text, double score) {
        static PassageView of(Passage p) {
            return new PassageView(p.chunkId().toString(), p.documentId().toString(), p.versionNo(), p.title(),
                    p.pageStart(), p.pageEnd(), p.section(), p.chunkType(), p.text(), p.score());
        }
    }

    record OmittedDocument(UUID documentId, String filename, String status) {
        static OmittedDocument of(DocumentAvailability d) {
            return new OmittedDocument(d.documentId(), d.filename(), d.status());
        }
    }

    record SearchResponse(List<PassageView> passages, List<OmittedDocument> omittedDocuments) {}

    record NoteItem(UUID noteId, String title, String body) {}

    record FindingItem(UUID findingId, String findingType, String category, String statement, boolean stale,
                       boolean unverifiedAcknowledged, List<ContextFinding.Quote> quotes) {}

    record OutputItem(UUID outputId, UUID executionId, String agentId, String summary, Instant createdAt) {}

    record MessageItem(long seq, String author, String content) {
        static MessageItem of(Message m) {
            return new MessageItem(m.seq(), m.authorType().name(), m.content());
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record ConversationItem(String summary, long summaryThroughSeq, List<MessageItem> recent,
                            List<MessageItem> pending) {}

    /** Ch.8.2 context sources, bounded by the Core; the runtime applies the token budgets. */
    record ContextResponse(ProjectHeader project, List<NoteItem> notes, List<FindingItem> findings,
                           List<OutputItem> outputs, ConversationItem conversation,
                           List<OmittedDocument> omittedDocuments, List<CitableSource> sources) {
        static ContextResponse of(ExecutionContextService.Context c) {
            var conv = c.conversation();
            return new ContextResponse(c.project(),
                    c.notes().stream().map(n -> new NoteItem(n.id(), n.title(), n.body())).toList(),
                    c.findings().stream().map(f -> new FindingItem(f.findingId(), f.findingType(), f.category(),
                            f.statement(), f.stale(), f.unverifiedAcknowledged(), f.evidence())).toList(),
                    c.outputs().stream().map(o -> new OutputItem(o.outputId(), o.executionId(), o.agentId(),
                            o.summary(), o.createdAt())).toList(),
                    new ConversationItem(conv.summary(), conv.summaryThroughSeq(),
                            conv.recent().stream().map(MessageItem::of).toList(),
                            conv.pending().stream().map(MessageItem::of).toList()),
                    c.unavailableDocuments().stream().map(OmittedDocument::of).toList(), c.sources());
        }
    }

    record SummaryRequest(@NotNull @Min(1) Long throughSeq,
                          @NotBlank @Size(max = ConversationContext.SUMMARY_MAX) String summary) {}

    record SummaryResponse(boolean stored) {}

    private final WorkerService worker;
    private final ExecutionContextService context;

    InternalExecutionController(WorkerService worker, ExecutionContextService context) {
        this.worker = worker;
        this.context = context;
    }

    @PostMapping("/attempts")
    ResponseEntity<ClaimResponse> claim(@PathVariable UUID executionId, @Valid @RequestBody ClaimRequest body) {
        return ResponseEntity.status(HttpStatus.CREATED).body(ClaimResponse.of(worker.claim(executionId, body.workerId())));
    }

    @PostMapping("/knowledge/search")
    SearchResponse search(@PathVariable UUID executionId,
                          @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                          @Valid @RequestBody SearchRequest body) {
        SearchResult r = worker.searchKnowledge(grant, executionId, body.queries(), body.limit(), body.embeddings(),
                body.embeddingModel(), body.documentIds(), body.chunkTypes());
        return new SearchResponse(r.passages().stream().map(PassageView::of).toList(),
                r.omittedDocuments().stream().map(OmittedDocument::of).toList());
    }

    /** One selected document's chunks in reading order; backs pdf_reader and pdf_table_extractor (D56). */
    @GetMapping("/documents/{documentId}/chunks")
    DocumentChunksResponse documentChunks(@PathVariable UUID executionId, @PathVariable UUID documentId,
                                          @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                                          @RequestParam(required = false) Integer pageFrom,
                                          @RequestParam(required = false) Integer pageTo,
                                          @RequestParam(required = false) List<String> types) {
        DocumentRead r = worker.readDocument(grant, executionId, documentId, pageFrom, pageTo, types);
        return new DocumentChunksResponse(r.documentId(), r.title(),
                r.chunks().stream().map(PassageView::of).toList());
    }

    record DocumentChunksResponse(UUID documentId, String title, List<PassageView> chunks) {}

    record DataFileColumnInfo(String name, String type, int missing, int distinct) {}

    /** The run's data file: its profile and the CSV text (UTF-8, BOM removed). */
    record DataFileContentResponse(UUID dataFileId, String filename, int rowCount, String delimiter,
                                   List<DataFileColumnInfo> columns, String text) {}

    @GetMapping("/data-files/{dataFileId}")
    DataFileContentResponse dataFile(@PathVariable UUID executionId, @PathVariable UUID dataFileId,
                                     @RequestHeader(name = GRANT_HEADER, required = false) String grant) {
        var c = worker.readDataFile(grant, executionId, dataFileId);
        var f = c.file();
        return new DataFileContentResponse(f.id(), f.filename(), f.rowCount(), String.valueOf(f.delimiter()),
                f.columns().stream().map(x -> new DataFileColumnInfo(x.name(), x.type(), x.missing(), x.distinct()))
                        .toList(), c.text());
    }

    @GetMapping("/context")
    ContextResponse context(@PathVariable UUID executionId,
                            @RequestHeader(name = GRANT_HEADER, required = false) String grant) {
        return ContextResponse.of(context.context(grant, executionId));
    }

    @PostMapping("/attempts/{attemptNo}/conversation-summary")
    SummaryResponse summary(@PathVariable UUID executionId, @PathVariable int attemptNo,
                            @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                            @Valid @RequestBody SummaryRequest body) {
        return new SummaryResponse(context.saveSummary(grant, executionId, attemptNo, body.throughSeq(),
                body.summary()));
    }

    @PostMapping("/attempts/{attemptNo}/heartbeat")
    HeartbeatResponse heartbeat(@PathVariable UUID executionId, @PathVariable int attemptNo,
                                @RequestHeader(name = GRANT_HEADER, required = false) String grant) {
        return HeartbeatResponse.of(worker.heartbeat(grant, executionId, attemptNo));
    }

    @PostMapping("/attempts/{attemptNo}/events")
    ResponseEntity<EventResponse> event(@PathVariable UUID executionId, @PathVariable int attemptNo,
                                        @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                                        @Valid @RequestBody EventRequest body) {
        int seq = worker.event(grant, executionId, attemptNo, body.type(), body.data());
        return ResponseEntity.status(HttpStatus.CREATED).body(new EventResponse(seq));
    }

    @PostMapping("/attempts/{attemptNo}/tool-logs")
    ResponseEntity<Void> toolLogs(@PathVariable UUID executionId, @PathVariable int attemptNo,
                                  @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                                  @Valid @RequestBody ToolLogBatch body) {
        worker.toolLogs(grant, executionId, attemptNo, body.items().stream()
                .map(i -> new ToolLog(i.callId(), i.toolId(), i.outcome(), i.argsRedacted(), i.resultDigest(),
                        i.resultSummary(), i.latencyMs(), i.costMicroUsd() == null ? 0 : i.costMicroUsd()))
                .toList());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/attempts/{attemptNo}/usage")
    ResponseEntity<Void> usage(@PathVariable UUID executionId, @PathVariable int attemptNo,
                               @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                               @Valid @RequestBody UsageBatch body) {
        worker.usage(grant, executionId, attemptNo, body.items().stream()
                .map(i -> new Usage(i.purpose(), i.provider(), i.model(), i.inputTokens(),
                        i.cachedTokens() == null ? 0 : i.cachedTokens(), i.outputTokens(),
                        i.costMicroUsd() == null ? 0 : i.costMicroUsd(), i.latencyMs() == null ? 0 : i.latencyMs()))
                .toList());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/attempts/{attemptNo}/result")
    ResultResponse result(@PathVariable UUID executionId, @PathVariable int attemptNo,
                          @RequestHeader(name = GRANT_HEADER, required = false) String grant,
                          @Valid @RequestBody ResultRequest body) {
        ExecutionStatus s = worker.result(grant, executionId, attemptNo, new Result(body.status(), body.output(),
                body.question(), body.validationNotes(), body.contextManifest(), body.errorClass(), body.errorCode(),
                body.errorMessage(), body.retryAfterSeconds(), body.evidenceChecks() == null ? null
                : body.evidenceChecks().stream().map(c -> new EvidenceCheck(c.claimIndex(), c.evidenceIndex(),
                        c.verdict(), c.verifier())).toList(),
                body.sourceChecks() == null ? null : body.sourceChecks().stream().map(c -> new SourceCheck(
                        c.candidateIndex(), c.status(), c.registry(),
                        c.mismatches() == null ? List.of() : c.mismatches(), c.checkedAt())).toList()));
        return new ResultResponse(s.name());
    }
}
