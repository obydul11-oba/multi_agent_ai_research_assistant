package ai.researchworkspace.document.domain;

import java.time.Instant;
import java.util.UUID;

/** A logical uploaded document (Ch.17.3 {@code documents}); its file revisions are {@link DocumentVersion}s. */
public record Document(UUID id, UUID projectId, UUID uploadedBy, UUID sourceId, String filename,
                       UUID currentVersionId, DocumentStatus status, Instant createdAt) {}
