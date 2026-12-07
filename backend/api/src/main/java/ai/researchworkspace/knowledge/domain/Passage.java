package ai.researchworkspace.knowledge.domain;

import java.util.UUID;

/**
 * A retrieved chunk, in the shape the runtime's {@code Passage} model expects (blueprint Ch.11.6, Ch.15.9):
 * chunk and document ids, a title, page and section for citation, and the text.
 */
public record Passage(UUID chunkId, UUID documentId, String title, int pageStart, String section, String text,
                      double score) {}
