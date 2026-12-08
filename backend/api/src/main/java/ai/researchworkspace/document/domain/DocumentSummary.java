package ai.researchworkspace.document.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * One row of the document list: the document with its current version. {@code warningCount} counts the extraction
 * warnings of that version's quality report (Ch.22.1); the status endpoint gives their text.
 */
public record DocumentSummary(UUID id, String filename, DocumentStatus status, Integer versionNo, Long sizeBytes,
                              Integer pageCount, int warningCount, Instant createdAt) {}
