package ai.researchworkspace.document.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.repository.OutboxRepository;
import ai.researchworkspace.document.domain.ChunkInput;
import ai.researchworkspace.document.domain.DocumentCommands;
import ai.researchworkspace.document.domain.DocumentErrorCodes;
import ai.researchworkspace.document.domain.DocumentStatus;
import ai.researchworkspace.document.domain.IngestionClaim;
import ai.researchworkspace.document.domain.IngestionLimits;
import ai.researchworkspace.document.domain.IngestionOutcome;
import ai.researchworkspace.document.domain.IngestionStage;
import ai.researchworkspace.document.domain.UploadPolicy;
import ai.researchworkspace.document.repository.ChunkRepository;
import ai.researchworkspace.document.repository.DocumentRepository;
import ai.researchworkspace.document.repository.IngestionJobRepository;
import ai.researchworkspace.document.repository.IngestionJobRepository.JobContext;
import ai.researchworkspace.knowledge.service.DocumentKnowledge;
import ai.researchworkspace.storage.repository.ObjectStore;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The Core's side of document processing (blueprint Ch.15.3 steps 4-7, Ch.19.4 ingestion endpoints, Ch.22). Python
 * parses, chunks and embeds; Java owns every row. A worker claims a job and receives presigned URLs, renews its lease
 * with progress calls, sends chunk and vector batches that are stored inactive and idempotently by ordinal, and
 * completes: one transaction then activates the version's chunks, makes it current, marks the document READY or
 * PARTIAL and flags findings that quote older versions as stale. Every callback names its attempt; a callback from an
 * attempt that no longer holds the job gets 409 and must stop (Ch.19.7). The project always comes from the job row.
 */
@Service
public class IngestionService {
    private static final Logger log = LoggerFactory.getLogger(IngestionService.class);
    static final String LEASE_EXPIRED = "LEASE_EXPIRED";

    public record Completion(String jobStatus, DocumentStatus documentStatus) {}

    private final IngestionJobRepository jobs;
    private final ChunkRepository chunks;
    private final DocumentRepository documents;
    private final OutboxRepository outbox;
    private final ObjectStore store;
    private final DocumentKnowledge knowledge;
    private final IngestionLimits limits;
    private final TransactionTemplate tx;
    private final Clock clock;

    public IngestionService(IngestionJobRepository jobs, ChunkRepository chunks, DocumentRepository documents,
                            OutboxRepository outbox, ObjectStore store, DocumentKnowledge knowledge,
                            IngestionLimits limits, PlatformTransactionManager transactions, Clock clock) {
        this.jobs = jobs;
        this.chunks = chunks;
        this.documents = documents;
        this.outbox = outbox;
        this.store = store;
        this.knowledge = knowledge;
        this.limits = limits;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /**
     * Claims a QUEUED job, or a RUNNING one whose lease ran out. 409 JOB_NOT_CLAIMABLE otherwise (another worker holds
     * it, it finished, or its document was deleted): the worker acknowledges and drops the message (Ch.19.7).
     */
    public IngestionClaim claim(UUID jobId, String workerId) {
        IngestionClaim claim = tx.execute(s -> {
            JobContext c = jobs.lockContext(jobId).orElseThrow(() -> ApiException.notFound("Ingestion job not found"));
            boolean lostLease = "RUNNING".equals(c.status()) && c.leaseExpiresAt() != null
                    && c.leaseExpiresAt().isBefore(clock.instant());
            if (c.documentDeleted() || !("QUEUED".equals(c.status()) || lostLease)) {
                throw ApiException.conflict(DocumentErrorCodes.JOB_NOT_CLAIMABLE,
                        "The ingestion job is " + c.status().toLowerCase() + (c.documentDeleted() ? " (deleted)" : ""));
            }
            Instant lease = jobs.claim(jobId, limits.lease());
            ChunkRepository.Stored stored = chunks.stored(c.versionId());
            String extractKey = UploadPolicy.extractionKey(c.projectId(), c.documentId(), c.versionNo());
            return new IngestionClaim(jobId, c.attemptCount() + 1, lease, c.projectId(), c.documentId(),
                    c.versionId(), c.versionNo(), c.filename(), c.sha256(), c.sizeBytes(), c.stage(),
                    store.presignGet(c.objectKey(), limits.sourceUrlTtl()).url(),
                    store.presignPutForService(extractKey, "application/json", limits.extractUrlTtl()).url(),
                    c.extractedTextKey() == null ? null
                            : store.presignGet(c.extractedTextKey(), limits.extractUrlTtl()).url(),
                    stored.count(), stored.model());
        });
        log.info("ingestion job {} claimed by {} (attempt {}, resume at stage {}, {} chunks stored)", jobId, workerId,
                claim.attemptNo(), claim.stage(), claim.storedChunks());
        return claim;
    }

    /** Renews the lease and records the stage; {@code extracted} reports that the extraction was saved. */
    public Instant progress(UUID jobId, int attemptNo, String stage, boolean extracted) {
        if (stage != null && !IngestionStage.ALL.contains(stage)) {
            throw ApiException.badRequest("unknown stage " + stage);
        }
        return tx.execute(s -> {
            JobContext c = held(jobId, attemptNo);
            if (extracted) {
                documents.setExtractedTextKey(c.versionId(),
                        UploadPolicy.extractionKey(c.projectId(), c.documentId(), c.versionNo()));
            }
            return jobs.renew(jobId, limits.lease(), stage);
        });
    }

    /** Stores a batch of chunks with their vectors, inactive (Ch.15.3 step 5). Idempotent by ordinal. */
    public int putChunks(UUID jobId, int attemptNo, String embeddingModel, List<ChunkInput> batch) {
        validate(embeddingModel, batch);
        return tx.execute(s -> {
            JobContext c = held(jobId, attemptNo);
            for (ChunkInput chunk : batch) {
                chunks.upsert(c.projectId(), c.versionId(), chunk, embeddingModel);
            }
            jobs.renew(jobId, limits.lease(), null);
            return batch.size();
        });
    }

    /** Activates the version (READY or PARTIAL) or records the failure (Ch.15.3 step 6, Ch.22.4). */
    public Completion complete(UUID jobId, int attemptNo, IngestionOutcome o) {
        String outcome = o.outcome() == null ? "" : o.outcome();
        return switch (outcome) {
            case IngestionOutcome.FAILED -> tx.execute(s -> fail(held(jobId, attemptNo), o.errorCode(),
                    o.message(), o.retryable(), o));
            case IngestionOutcome.READY, IngestionOutcome.PARTIAL -> tx.execute(s -> activate(held(jobId, attemptNo), o));
            default -> throw ApiException.badRequest("outcome must be READY, PARTIAL or FAILED");
        };
    }

    /** Lease reaper (Ch.19.7 "Worker dies"): an abandoned job goes back to the queue, or fails after the last try. */
    public int reapOnce() {
        int done = 0;
        for (UUID id : jobs.expiredLeases(50)) {
            Boolean acted = tx.execute(s -> {
                JobContext c = jobs.lockContext(id).orElse(null);
                if (c == null || !"RUNNING".equals(c.status()) || c.leaseExpiresAt() == null
                        || !c.leaseExpiresAt().isBefore(clock.instant())) {
                    return false;
                }
                fail(c, LEASE_EXPIRED, "The ingestion worker stopped responding", true, null);
                return true;
            });
            if (Boolean.TRUE.equals(acted)) {
                done++;
            }
        }
        return done;
    }

    // ---- outcomes -----------------------------------------------------------------------------------------------

    private Completion activate(JobContext c, IngestionOutcome o) {
        int n = o.chunkCount() == null ? -1 : o.chunkCount();
        if (n < 0) {
            throw ApiException.badRequest("chunkCount is required");
        }
        if (o.pageCount() == null || o.pageCount() < 1 || o.pageCount() > IngestionLimits.MAX_PAGES) {
            throw ApiException.badRequest("pageCount must be 1-" + IngestionLimits.MAX_PAGES);
        }
        if (n > 0 && (o.embeddingModel() == null || chunks.completeUpTo(c.versionId(), n, o.embeddingModel()) != n)) {
            throw new ApiException(422, DocumentErrorCodes.CHUNKS_INCOMPLETE,
                    "Not every chunk 0.." + (n - 1) + " is stored with a vector of the reported model");
        }
        chunks.deleteFrom(c.versionId(), n);
        DocumentStatus status = IngestionOutcome.PARTIAL.equals(o.outcome()) ? DocumentStatus.PARTIAL
                : DocumentStatus.READY;
        documents.recordProcessing(c.versionId(), o.pageCount(), report(o, n), o.metadata(), o.pipelineVersion());
        jobs.finish(c.jobId(), "SUCCEEDED", IngestionStage.DONE, null);

        if (c.currentVersionNo() != null && c.versionNo() < c.currentVersionNo()) {
            // An older version finished after a newer one became current: keep it, but inactive.
            log.info("document {} v{} processed after v{}; not activated", c.documentId(), c.versionNo(),
                    c.currentVersionNo());
            return new Completion("SUCCEEDED", DocumentStatus.valueOf(c.documentStatus()));
        }
        chunks.activateOnly(c.projectId(), c.documentId(), c.versionId());
        documents.setCurrentVersion(c.documentId(), c.versionId(), status);
        int stale = knowledge.newVersionCurrent(c.projectId(), c.documentId(), c.versionId());
        knowledge.enrichUploadedPaper(c.projectId(), c.sourceId(), o.metadata());
        log.info("document {} v{} {}: {} pages, {} chunks, {} finding(s) now stale", c.documentId(), c.versionNo(),
                status, o.pageCount(), n, stale);
        return new Completion("SUCCEEDED", status);
    }

    private Completion fail(JobContext c, String errorCode, String message, boolean retryable, IngestionOutcome o) {
        String code = errorCode == null || errorCode.isBlank() ? "INGESTION_FAILED" : errorCode;
        if (retryable && c.attemptCount() < limits.maxAttempts()) {
            Duration delay = Duration.ofSeconds(30L << Math.max(0, c.attemptCount() - 1));
            jobs.requeue(c.jobId(), code);
            outbox.insert(DocumentCommands.STREAM, c.jobId(), DocumentCommands.ingest(c.jobId()), delay);
            log.info("ingestion job {} attempt {} failed ({}); retry in {} s", c.jobId(), c.attemptCount(), code,
                    delay.toSeconds());
            return new Completion("QUEUED", DocumentStatus.valueOf(c.documentStatus()));
        }
        jobs.finish(c.jobId(), "FAILED", null, code);
        Map<String, Object> quality = new LinkedHashMap<>();
        quality.put("error", Map.of("code", code, "message", message == null ? "" : truncate(message, 500)));
        if (o != null && o.warnings() != null) {
            quality.put("warnings", o.warnings().stream().limit(50).map(w -> truncate(w, 300)).toList());
        }
        documents.recordProcessing(c.versionId(), o == null ? null : validPages(o.pageCount()), quality, Map.of(),
                o == null ? null : o.pipelineVersion());
        DocumentStatus status = DocumentStatus.valueOf(c.documentStatus());
        if (c.currentVersionId() == null) {   // nothing usable: the document failed (Ch.22.1 "readable reason")
            status = DocumentStatus.FAILED;
            documents.setStatus(c.documentId(), status);
        }
        log.info("ingestion job {} failed: {}", c.jobId(), code);
        return new Completion("FAILED", status);
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    /** The job, provided this attempt still holds it (RUNNING, same attempt, document not deleted); else 409. */
    private JobContext held(UUID jobId, int attemptNo) {
        JobContext c = jobs.lockContext(jobId).orElseThrow(() -> ApiException.notFound("Ingestion job not found"));
        if (!"RUNNING".equals(c.status()) || c.attemptCount() != attemptNo || c.documentDeleted()) {
            throw ApiException.conflict(DocumentErrorCodes.ATTEMPT_SUPERSEDED,
                    "Attempt " + attemptNo + " no longer holds this ingestion job");
        }
        return c;
    }

    private static void validate(String model, List<ChunkInput> batch) {
        if (model == null || model.isBlank() || model.length() > 100) {
            throw ApiException.badRequest("embeddingModel is required (at most 100 characters)");
        }
        if (batch == null || batch.isEmpty() || batch.size() > IngestionLimits.MAX_BATCH) {
            throw ApiException.badRequest("a batch holds 1-" + IngestionLimits.MAX_BATCH + " chunks");
        }
        Set<Integer> seen = new HashSet<>();
        for (ChunkInput c : batch) {
            String at = "chunk " + c.ordinal() + ": ";
            if (c.ordinal() < 0 || !seen.add(c.ordinal())) {
                throw ApiException.badRequest(at + "ordinals must be unique and not negative");
            }
            if (c.chunkType() == null || !ChunkInput.TYPES.contains(c.chunkType())) {
                throw ApiException.badRequest(at + "chunkType must be one of " + ChunkInput.TYPES);
            }
            if (c.pageStart() < 1 || c.pageEnd() < c.pageStart() || c.pageEnd() > IngestionLimits.MAX_PAGES) {
                throw ApiException.badRequest(at + "pages must satisfy 1 <= pageStart <= pageEnd <= "
                        + IngestionLimits.MAX_PAGES);
            }
            if (c.content() == null || c.content().isBlank() || c.content().length() > IngestionLimits.MAX_CHUNK_CHARS) {
                throw ApiException.badRequest(at + "content must be 1-" + IngestionLimits.MAX_CHUNK_CHARS
                        + " characters");
            }
            if (c.content().indexOf('\u0000') >= 0) {
                throw ApiException.badRequest(at + "content must not contain NUL characters");
            }
            if (c.tokenCount() < 0 || (c.sectionPath() != null && c.sectionPath().length() > 1000)) {
                throw ApiException.badRequest(at + "tokenCount or sectionPath out of range");
            }
            if (c.embedding() == null || c.embedding().size() != IngestionLimits.EMBEDDING_DIMENSIONS
                    || c.embedding().stream().anyMatch(v -> v == null || !Double.isFinite(v))) {
                throw ApiException.badRequest(at + "embedding must have " + IngestionLimits.EMBEDDING_DIMENSIONS
                        + " finite numbers");
            }
        }
    }

    private static Map<String, Object> report(IngestionOutcome o, int chunkCount) {
        Map<String, Object> q = new LinkedHashMap<>(o.qualityReport() == null ? Map.of() : o.qualityReport());
        q.put("warnings", o.warnings() == null ? List.of()
                : o.warnings().stream().limit(50).map(w -> truncate(w, 300)).toList());
        q.put("chunkCount", chunkCount);
        q.put("embeddingModel", o.embeddingModel());
        return q;
    }

    private static Integer validPages(Integer n) {
        return n != null && n >= 1 ? n : null;
    }

    private static String truncate(String s, int max) {
        return s == null || s.length() <= max ? s : s.substring(0, max);
    }
}
