package ai.researchworkspace.document.domain;

import java.util.UUID;

/**
 * One stored passage with where it sits (Ch.24.6: the quote is shown "in context, page and section"). {@code active}
 * is false for passages of a version that is no longer current; they stay readable as cited evidence.
 */
public record ChunkView(UUID chunkId, UUID documentId, String filename, int versionNo, String chunkType,
                        String section, int pageStart, int pageEnd, String content, boolean active) {}
