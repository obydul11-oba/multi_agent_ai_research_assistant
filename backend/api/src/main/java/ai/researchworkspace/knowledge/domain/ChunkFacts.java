package ai.researchworkspace.knowledge.domain;

import java.util.UUID;

/** What evidence needs from a cited chunk: its text (to locate the quote), page, section and the document's source. */
public record ChunkFacts(UUID chunkId, String content, int pageStart, String section, UUID sourceId) {}
