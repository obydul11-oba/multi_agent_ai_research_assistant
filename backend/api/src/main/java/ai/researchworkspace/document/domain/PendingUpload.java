package ai.researchworkspace.document.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A registered upload waiting for its completion call ({@code document_uploads}, V4): the key, size, type and hash
 * the presigned URL was limited to and that the stored object must match.
 */
public record PendingUpload(UUID id, UUID projectId, UUID documentId, int versionNo, String objectKey, String filename,
                            String sha256, long sizeBytes, String mimeType, UUID requestedBy, Instant expiresAt,
                            Instant createdAt) {}
