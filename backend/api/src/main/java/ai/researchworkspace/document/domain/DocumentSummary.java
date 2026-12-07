package ai.researchworkspace.document.domain;

import java.time.Instant;
import java.util.UUID;

/** One row of the document list: the document with its current (or only pending) version. */
public record DocumentSummary(UUID id, String filename, DocumentStatus status, Integer versionNo, Long sizeBytes,
                              Integer pageCount, Instant createdAt) {}
