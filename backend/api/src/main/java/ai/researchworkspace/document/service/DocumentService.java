package ai.researchworkspace.document.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.common.repository.OutboxRepository;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.document.domain.Document;
import ai.researchworkspace.document.domain.DocumentCommands;
import ai.researchworkspace.document.domain.DocumentErrorCodes;
import ai.researchworkspace.document.domain.DocumentLimits;
import ai.researchworkspace.document.domain.DocumentStatus;
import ai.researchworkspace.document.domain.DocumentSummary;
import ai.researchworkspace.document.domain.DocumentVersion;
import ai.researchworkspace.document.domain.IngestionJob;
import ai.researchworkspace.document.domain.PendingUpload;
import ai.researchworkspace.document.domain.UploadPolicy;
import ai.researchworkspace.document.repository.DocumentRepository;
import ai.researchworkspace.document.repository.IngestionJobRepository;
import ai.researchworkspace.document.repository.UploadRepository;
import ai.researchworkspace.knowledge.service.DocumentKnowledge;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.ProjectAccess;
import ai.researchworkspace.storage.domain.ObjectFacts;
import ai.researchworkspace.storage.domain.PresignedUrl;
import ai.researchworkspace.storage.repository.ObjectStore;
import java.time.Clock;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Documents (blueprint Ch.15.3 steps 1-3, Ch.20.10, Ch.22.1 "Validation" and "Storage"). The browser uploads straight
 * to object storage through a presigned URL limited to one key, size and type; the completion call makes the Core read
 * the object back and check size, magic bytes and SHA-256 before it creates the version, the ingestion job and the
 * INGEST command in one transaction. Object storage I/O never happens inside a database transaction here.
 */
@Service
public class DocumentService {
    private static final Logger log = LoggerFactory.getLogger(DocumentService.class);

    public record Registered(UUID documentId, int versionNo, PresignedUrl upload) {}

    public record Completed(UUID documentId, DocumentStatus status, int versionNo) {}

    /** Processing status (Ch.20.10). {@code stage} and {@code jobStatus} are null before the first completion. */
    public record Status(UUID documentId, DocumentStatus status, Integer versionNo, String stage, String jobStatus,
                         String errorCode, String errorMessage, Integer pageCount, List<String> warnings) {}

    public record Deletion(DocumentStatus status, int affectedFindings) {}

    private final ProjectAccess access;
    private final DocumentRepository documents;
    private final UploadRepository uploads;
    private final IngestionJobRepository jobs;
    private final OutboxRepository outbox;
    private final ObjectStore store;
    private final DocumentKnowledge knowledge;
    private final AuditService audit;
    private final DocumentLimits limits;
    private final TransactionTemplate tx;
    private final Clock clock;

    public DocumentService(ProjectAccess access, DocumentRepository documents, UploadRepository uploads,
                           IngestionJobRepository jobs, OutboxRepository outbox, ObjectStore store,
                           DocumentKnowledge knowledge, AuditService audit, DocumentLimits limits,
                           PlatformTransactionManager transactions, Clock clock) {
        this.access = access;
        this.documents = documents;
        this.uploads = uploads;
        this.jobs = jobs;
        this.outbox = outbox;
        this.store = store;
        this.knowledge = knowledge;
        this.audit = audit;
        this.limits = limits;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    // ---- upload -------------------------------------------------------------------------------------------------

    /** POST .../documents: a new document in PENDING_UPLOAD and a presigned PUT for version 1. */
    public Registered register(UUID userId, UUID projectId, UploadPolicy.Request request) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        UploadPolicy.Checked file = UploadPolicy.check(request);
        UUID documentId = UUID.randomUUID();
        PendingUpload upload = tx.execute(s -> {
            documents.lockProjectUploads(projectId);
            rejectDuplicate(projectId, file.sha256());
            checkQuota(projectId, 1, file.sizeBytes());
            documents.insert(documentId, projectId, userId, file.filename());
            return newUpload(projectId, documentId, 1, file, userId);
        });
        return new Registered(documentId, 1, presign(upload));
    }

    /**
     * POST .../documents/{id}/versions: a presigned PUT for the next version (same flow). A previous upload that was
     * never completed is replaced, and its object, if one was PUT, removed.
     */
    public Registered registerVersion(UUID userId, UUID projectId, UUID documentId, UploadPolicy.Request request) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        UploadPolicy.Checked file = UploadPolicy.check(request);
        record Prepared(PendingUpload upload, List<String> replacedKeys) {}
        Prepared p = tx.execute(s -> {
            documents.lockProjectUploads(projectId);
            documents.lock(projectId, documentId).orElseThrow(DocumentService::notFound);
            List<String> replaced = uploads.deleteIncomplete(documentId);
            rejectDuplicate(projectId, file.sha256());
            checkQuota(projectId, 0, file.sizeBytes());
            int versionNo = documents.nextVersionNo(documentId);
            return new Prepared(newUpload(projectId, documentId, versionNo, file, userId), replaced);
        });
        deleteQuietly(p.replacedKeys());
        return new Registered(documentId, p.upload().versionNo(), presign(p.upload()));
    }

    /**
     * POST .../documents/{id}/complete. Missing object: 409 UPLOAD_MISSING (the upload stays pending, so the browser
     * can PUT again and retry). Wrong size, type or hash: the object is deleted and 422 FILE_REJECTED says why; a
     * document without any verified version becomes FAILED. A repeated call after success returns the same answer.
     */
    public Completed complete(UUID userId, UUID projectId, UUID documentId) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        Document doc = documents.find(projectId, documentId).orElseThrow(DocumentService::notFound);
        PendingUpload upload = uploads.pending(documentId).orElse(null);
        if (upload == null) {
            DocumentVersion latest = documents.latestVersion(projectId, documentId).orElseThrow(() ->
                    new ApiException(409, DocumentErrorCodes.UPLOAD_MISSING, "There is no upload to complete"));
            return new Completed(documentId, doc.status(), latest.versionNo());   // already completed
        }
        ObjectFacts facts = store.inspect(upload.objectKey(), DocumentLimits.MAX_FILE_BYTES).orElseThrow(() ->
                new ApiException(409, DocumentErrorCodes.UPLOAD_MISSING,
                        "The file has not been uploaded yet; PUT it to the upload URL first"));
        String rejection = UploadPolicy.rejection(upload, facts.sizeBytes(), facts.sha256(),
                facts.startsWith(UploadPolicy.PDF_MAGIC));
        if (rejection != null) {
            reject(projectId, documentId, upload);
            throw new ApiException(422, DocumentErrorCodes.FILE_REJECTED, rejection).with("reason", rejection);
        }
        Completed done = tx.execute(s -> {
            Document locked = documents.lock(projectId, documentId).orElseThrow(DocumentService::notFound);
            PendingUpload still = uploads.pending(documentId).orElse(null);
            if (still == null || !still.id().equals(upload.id())) {
                throw ApiException.conflict(DocumentErrorCodes.NOT_PENDING,
                        "This upload was replaced or completed by another request");
            }
            uploads.markCompleted(upload.id());
            UUID sourceId = locked.sourceId();
            if (sourceId == null) {
                sourceId = knowledge.createUploadedPaper(projectId, UploadPolicy.provisionalTitle(upload.filename()));
                documents.setSource(documentId, sourceId);
            }
            UUID versionId = documents.insertVersion(projectId, documentId, upload.versionNo(), upload.objectKey(),
                    facts.sha256(), facts.sizeBytes(), upload.mimeType());
            UUID jobId = jobs.insertQueued(projectId, versionId);
            outbox.insert(DocumentCommands.STREAM, jobId, DocumentCommands.ingest(jobId), Duration.ZERO);
            DocumentStatus status = locked.status();
            if (locked.currentVersionId() == null) {   // a new version leaves a usable document usable (Ch.22.4)
                status = DocumentStatus.PROCESSING;
                documents.setStatus(documentId, status);
            }
            return new Completed(documentId, status, upload.versionNo());
        });
        log.info("document {} v{} verified ({} bytes); ingestion queued", documentId, done.versionNo(),
                facts.sizeBytes());
        return done;
    }

    private void reject(UUID projectId, UUID documentId, PendingUpload upload) {
        tx.executeWithoutResult(s -> {
            Document locked = documents.lock(projectId, documentId).orElse(null);
            PendingUpload still = uploads.pending(documentId).orElse(null);
            if (locked == null || still == null || !still.id().equals(upload.id())) {
                return;
            }
            uploads.delete(upload.id());
            if (locked.currentVersionId() == null && documents.latestVersion(projectId, documentId).isEmpty()) {
                documents.setStatus(documentId, DocumentStatus.FAILED);
            }
        });
        deleteQuietly(List.of(upload.objectKey()));
    }

    // ---- reads --------------------------------------------------------------------------------------------------

    public Page<DocumentSummary> list(UUID userId, UUID projectId, String cursor, Integer limit) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        int size = Page.limit(limit);
        List<DocumentSummary> rows = documents.list(projectId, Cursor.decode(cursor), size);
        if (rows.size() <= size) {
            return new Page<>(rows, null);
        }
        List<DocumentSummary> page = rows.subList(0, size);
        DocumentSummary last = page.getLast();
        return new Page<>(page, new Cursor(last.createdAt(), last.id()).encode());
    }

    /** The newest verified version's processing state; warnings come from its quality report (Ch.22.1). */
    public Status status(UUID userId, UUID projectId, UUID documentId) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        Document doc = documents.find(projectId, documentId).orElseThrow(DocumentService::notFound);
        DocumentVersion v = documents.latestVersion(projectId, documentId).orElse(null);
        if (v == null) {
            return new Status(documentId, doc.status(), null, null, null, null, null, null, List.of());
        }
        IngestionJob job = jobs.latestFor(v.id()).orElse(null);
        String errorCode = job == null ? null : job.errorCode();
        return new Status(documentId, doc.status(), v.versionNo(), job == null ? null : job.stage(),
                job == null ? null : job.status(), errorCode, errorMessage(errorCode, job, v.qualityReport()),
                v.pageCount(), warnings(v.qualityReport()));
    }

    /** A short-lived download URL for one version (default: the current one, else the newest verified one). */
    public PresignedUrl content(UUID userId, UUID projectId, UUID documentId, Integer versionNo) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        Document doc = documents.find(projectId, documentId).orElseThrow(DocumentService::notFound);
        DocumentVersion v;
        if (versionNo != null) {
            v = documents.version(projectId, documentId, versionNo)
                    .orElseThrow(() -> ApiException.notFound("Version not found"));
        } else if (doc.currentVersionId() != null) {
            v = documents.versionById(projectId, doc.currentVersionId()).orElseThrow(DocumentService::notFound);
        } else {
            v = documents.latestVersion(projectId, documentId)
                    .orElseThrow(() -> ApiException.notFound("The document has no uploaded file yet"));
        }
        return store.presignGet(v.objectKey(), v.mimeType(), doc.filename(), limits.contentUrlTtl());
    }

    // ---- delete -------------------------------------------------------------------------------------------------

    /**
     * DELETE (Ch.20.10, Ch.17.8). In one transaction: the document leaves every list and retrieval, its chunks are
     * deactivated, open ingestion jobs are cancelled, citing findings become stale and their evidence keeps the quote
     * but points at the source. Files and rows are purged afterwards by {@link DocumentMaintenance#purgeOnce()}.
     */
    public Deletion delete(UUID userId, UUID projectId, UUID documentId) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        return tx.execute(s -> {
            Document doc = documents.lock(projectId, documentId).orElseThrow(DocumentService::notFound);
            if (documents.referencedByActiveRun(projectId, documentId)) {
                throw ApiException.conflict(DocumentErrorCodes.DOCUMENT_IN_USE,
                        "A run that has not finished uses this document; cancel it or wait for it to finish");
            }
            int affected = knowledge.findingsCiting(projectId, documentId);
            documents.markDeleting(documentId);
            documents.deactivateChunks(projectId, documentId);
            jobs.cancelOpen(projectId, documentId);
            if (doc.sourceId() != null) {
                knowledge.releaseDocument(projectId, documentId, doc.sourceId());
            }
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("filename", doc.filename());
            detail.put("affectedFindings", affected);
            audit.record(new AuditEvent(ActorType.USER, userId.toString(), projectId, "document.delete", "document",
                    documentId.toString(), Outcome.ALLOWED, detail, null));
            return new Deletion(DocumentStatus.DELETING, affected);
        });
    }

    // ---- helpers ------------------------------------------------------------------------------------------------

    private PendingUpload newUpload(UUID projectId, UUID documentId, int versionNo, UploadPolicy.Checked file,
                                    UUID userId) {
        var u = new PendingUpload(UUID.randomUUID(), projectId, documentId, versionNo,
                UploadPolicy.objectKey(projectId, documentId, versionNo), file.filename(), file.sha256(),
                file.sizeBytes(), file.mimeType(), userId, clock.instant().plus(limits.uploadUrlTtl()), null);
        uploads.insert(u);
        return u;
    }

    private PresignedUrl presign(PendingUpload u) {
        return store.presignPut(u.objectKey(), u.mimeType(), u.sizeBytes(), limits.uploadUrlTtl());
    }

    private void rejectDuplicate(UUID projectId, String sha256) {
        documents.findByHash(projectId, sha256).ifPresent(existing -> {
            throw ApiException.conflict(DocumentErrorCodes.DUPLICATE_DOCUMENT,
                    "This file is already in the project").with("documentId", existing);
        });
    }

    private void checkQuota(UUID projectId, int newDocuments, long newBytes) {
        DocumentRepository.Usage u = documents.usage(projectId);
        if (u.documents() + newDocuments > limits.maxPerProject()) {
            throw ApiException.conflict(DocumentErrorCodes.QUOTA_EXCEEDED,
                    "The project already holds " + limits.maxPerProject() + " documents");
        }
        if (u.bytes() + newBytes > limits.maxBytesPerProject()) {
            throw ApiException.conflict(DocumentErrorCodes.QUOTA_EXCEEDED, "The project's storage quota is full");
        }
    }

    private void deleteQuietly(List<String> keys) {
        try {
            store.delete(keys);
        } catch (RuntimeException e) {   // the sweeper and purge remove leftovers later
            log.warn("could not delete {} object(s) now: {}", keys.size(), e.toString());
        }
    }

    /**
     * Ch.22.1 "reject with a readable reason": a rejected file shows the worker's reason; any other failure a fixed
     * sentence, so internal error text never reaches the user. Null while the job is not FAILED.
     */
    private static String errorMessage(String errorCode, IngestionJob job, Map<String, Object> report) {
        if (job == null || !"FAILED".equals(job.status())) {
            return null;
        }
        if (DocumentErrorCodes.FILE_REJECTED.equals(errorCode) && report != null
                && report.get("error") instanceof Map<?, ?> error && error.get("message") instanceof String m
                && !m.isBlank()) {
            return m;
        }
        return "The document could not be processed. Upload it again, or try another copy of the file.";
    }

    private static List<String> warnings(Map<String, Object> report) {
        return report != null && report.get("warnings") instanceof List<?> l
                ? l.stream().map(String::valueOf).toList() : List.of();
    }

    private static ApiException notFound() {
        return ApiException.notFound("Document not found");
    }
}
