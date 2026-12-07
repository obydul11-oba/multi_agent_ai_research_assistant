package ai.researchworkspace.document.domain;

import java.time.Instant;
import java.util.UUID;

/** Processing of one document version by the Python ingestion worker (Ch.17.3 {@code ingestion_jobs}, Ch.22). */
public record IngestionJob(UUID id, UUID documentVersionId, String status, String stage, int attemptCount,
                           String errorCode, Instant createdAt, Instant finishedAt) {
    public static final String QUEUED = "QUEUED";
    public static final String FIRST_STAGE = "VALIDATE";
}
