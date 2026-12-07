package ai.researchworkspace.document.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** One verified file revision (Ch.17.3 {@code document_versions}); created only after the upload was checked. */
public record DocumentVersion(UUID id, UUID documentId, int versionNo, String objectKey, String sha256, long sizeBytes,
                              String mimeType, Integer pageCount, Map<String, Object> qualityReport,
                              Instant createdAt) {}
