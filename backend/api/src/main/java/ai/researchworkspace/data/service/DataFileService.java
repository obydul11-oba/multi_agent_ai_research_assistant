package ai.researchworkspace.data.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.data.domain.CsvProfile;
import ai.researchworkspace.data.domain.DataFile;
import ai.researchworkspace.data.domain.DataFileErrorCodes;
import ai.researchworkspace.data.domain.DataFilePolicy;
import ai.researchworkspace.data.repository.DataFileRepository;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.ProjectAccess;
import ai.researchworkspace.storage.domain.PresignedUrl;
import ai.researchworkspace.storage.repository.ObjectStore;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Tabular data files (FR-18, D86). Uploaded like documents (Ch.15.3: register, PUT to a presigned URL limited to one
 * key, size and type, complete); at completion the Core reads the file back, checks its size and SHA-256 and profiles
 * it ({@link CsvProfile}). A file that fails is kept as FAILED with a readable reason and its object removed. Agents
 * read a READY file only through the execution-scoped internal route ({@link #readForExecution}).
 */
@Service
public class DataFileService {
    private static final Logger log = LoggerFactory.getLogger(DataFileService.class);
    static final int SWEEP_BATCH = 50;

    public record Registered(DataFile file, PresignedUrl upload) {}

    /** A READY file's profile and text, for an agent run. */
    public record Content(DataFile file, String text) {}

    private final ProjectAccess access;
    private final DataFileRepository files;
    private final ObjectStore store;
    private final AuditService audit;
    private final TransactionTemplate tx;
    private final Clock clock;

    public DataFileService(ProjectAccess access, DataFileRepository files, ObjectStore store, AuditService audit,
                           PlatformTransactionManager transactions, Clock clock) {
        this.access = access;
        this.files = files;
        this.store = store;
        this.audit = audit;
        this.tx = new TransactionTemplate(transactions);
        this.clock = clock;
    }

    /** POST .../data-files: a PENDING file and a presigned PUT. 409 for the same content or a full project. */
    public Registered register(UUID userId, UUID projectId, DataFilePolicy.Request request) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        DataFilePolicy.Checked file = DataFilePolicy.check(request);
        UUID id = UUID.randomUUID();
        String key = DataFilePolicy.objectKey(projectId, id);
        DataFile created = tx.execute(s -> {
            files.lockProject(projectId);
            files.findByHash(projectId, file.sha256()).ifPresent(existing -> {
                throw ApiException.conflict(DataFileErrorCodes.DUPLICATE_DATA_FILE,
                        "This file is already in the project").with("dataFileId", existing);
            });
            if (files.countLive(projectId) >= DataFilePolicy.MAX_PER_PROJECT) {
                throw ApiException.conflict(DataFileErrorCodes.QUOTA_EXCEEDED,
                        "The project already holds " + DataFilePolicy.MAX_PER_PROJECT + " data files");
            }
            files.insertPending(id, projectId, userId, file.filename(), key, file.sizeBytes(), file.sha256(),
                    clock.instant().plus(DataFilePolicy.PENDING_RETENTION));
            return files.find(projectId, id).orElseThrow();
        });
        PresignedUrl upload = store.presignPut(key, DataFilePolicy.CSV, file.sizeBytes(), DataFilePolicy.UPLOAD_TTL);
        return new Registered(created, upload);
    }

    /**
     * POST .../data-files/{id}/complete. No object yet: 409 UPLOAD_MISSING (PUT and retry). Wrong size or hash, or a
     * file that is not a usable CSV: FAILED with the reason, 422 FILE_REJECTED. Repeating the call returns the file.
     */
    public DataFile complete(UUID userId, UUID projectId, UUID id) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        DataFile f = files.find(projectId, id).orElseThrow(DataFileService::notFound);
        if (!DataFile.PENDING.equals(f.status())) {
            return f;
        }
        byte[] bytes = store.read(f.objectKey(), (int) DataFilePolicy.MAX_BYTES).orElseThrow(() ->
                new ApiException(409, DataFileErrorCodes.UPLOAD_MISSING,
                        "The file has not been uploaded yet; PUT it to the upload URL first"));
        String rejection = null;
        CsvProfile.Profile profile = null;
        if (bytes.length != f.sizeBytes()) {
            rejection = "The uploaded file's size does not match the registered size";
        } else if (!sha256(bytes).equals(f.sha256())) {
            rejection = "The uploaded file's SHA-256 does not match the registered one";
        } else {
            try {
                profile = CsvProfile.profile(bytes);
            } catch (CsvProfile.Invalid e) {
                rejection = e.getMessage();
            }
        }
        if (rejection != null) {
            String reason = rejection;
            tx.executeWithoutResult(s -> files.markFailed(id, reason, clock.instant()));
            deleteQuietly(f.objectKey());
            throw new ApiException(422, DataFileErrorCodes.FILE_REJECTED, reason).with("reason", reason);
        }
        CsvProfile.Profile p = profile;
        tx.executeWithoutResult(s -> files.markReady(id, p, clock.instant()));
        log.info("data file {} profiled: {} rows, {} columns", id, p.rowCount(), p.columns().size());
        return files.find(projectId, id).orElseThrow(DataFileService::notFound);
    }

    public List<DataFile> list(UUID userId, UUID projectId) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        return files.list(projectId, DataFilePolicy.MAX_PER_PROJECT * 4);
    }

    public DataFile get(UUID userId, UUID projectId, UUID id) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        return files.find(projectId, id).orElseThrow(DataFileService::notFound);
    }

    /** DELETE: the row and the object. 409 DATA_FILE_IN_USE while an unfinished run reads it. */
    public void delete(UUID userId, UUID projectId, UUID id) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        DataFile f = tx.execute(s -> {
            DataFile locked = files.lock(projectId, id).orElseThrow(DataFileService::notFound);
            if (files.referencedByActiveRun(projectId, id)) {
                throw ApiException.conflict(DataFileErrorCodes.DATA_FILE_IN_USE,
                        "A run that has not finished uses this data file; cancel it or wait for it to finish");
            }
            files.delete(id);
            Map<String, Object> detail = new LinkedHashMap<>();
            detail.put("filename", locked.filename());
            audit.record(new AuditEvent(ActorType.USER, userId.toString(), projectId, "data_file.delete",
                    "data_file", id.toString(), Outcome.ALLOWED, detail, null));
            return locked;
        });
        deleteQuietly(f.objectKey());
    }

    // ---- for other modules --------------------------------------------------------------------------------------

    /** READY data files of the project (the DATA_FILE prerequisite, A37). */
    public int readyCount(UUID projectId) {
        return files.countReady(projectId);
    }

    /** The file if it belongs to the project; the caller has authorised the project. */
    public Optional<DataFile> find(UUID projectId, UUID id) {
        return files.find(projectId, id);
    }

    /**
     * The file and its text for an agent run. The caller has checked the execution grant and that the run's input
     * names this file. 409 DATA_FILE_NOT_READY when it is not READY.
     */
    public Content readForExecution(UUID projectId, UUID id) {
        DataFile f = files.find(projectId, id).orElseThrow(DataFileService::notFound);
        if (!f.ready()) {
            throw ApiException.conflict(DataFileErrorCodes.DATA_FILE_NOT_READY, "The data file is not ready");
        }
        byte[] bytes = store.read(f.objectKey(), (int) DataFilePolicy.MAX_BYTES).orElseThrow(DataFileService::notFound);
        String text = new String(bytes, StandardCharsets.UTF_8);
        return new Content(f, text.startsWith("﻿") ? text.substring(1) : text);
    }

    /** Removes PENDING files never completed within the retention, with any object already PUT. */
    public int sweepOnce() {
        Integer n = tx.execute(s -> {
            int removed = 0;
            for (DataFile f : files.abandoned(clock.instant(), SWEEP_BATCH)) {
                store.delete(f.objectKey());
                files.delete(f.id());
                removed++;
            }
            return removed;
        });
        return n == null ? 0 : n;
    }

    private void deleteQuietly(String key) {
        try {
            store.delete(key);
        } catch (RuntimeException e) {
            log.warn("could not delete data file object now: {}", e.toString());
        }
    }

    private static ApiException notFound() {
        return ApiException.notFound("Data file not found");
    }

    private static String sha256(byte[] bytes) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
