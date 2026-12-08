package ai.researchworkspace.data.domain;

import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** A tabular data file of a project (FR-18, D86): its upload, status and profile. */
public record DataFile(UUID id, UUID projectId, UUID uploadedBy, String filename, String objectKey, long sizeBytes,
                       String sha256, String status, Integer rowCount, Character delimiter,
                       List<CsvProfile.Column> columns,
                       String failureReason, Instant expiresAt, Instant createdAt, Instant completedAt) {
    public static final String PENDING = "PENDING";
    public static final String READY = "READY";
    public static final String FAILED = "FAILED";

    public boolean ready() {
        return READY.equals(status);
    }
}
