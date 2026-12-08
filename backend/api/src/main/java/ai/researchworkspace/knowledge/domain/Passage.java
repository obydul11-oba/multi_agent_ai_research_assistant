package ai.researchworkspace.knowledge.domain;

import java.util.UUID;

/**
 * A retrieved chunk (blueprint Ch.8.2, Ch.15.5, Ch.15.9): chunk, document and version ids, title, pages and section
 * for citation, the text, a short plain-text snippet around the matched terms, and the fused score.
 */
public record Passage(UUID chunkId, UUID documentId, int versionNo, String title, int pageStart, int pageEnd,
                      String section, String chunkType, String text, String snippet, double score) {

    public Passage withScore(double newScore) {
        return new Passage(chunkId, documentId, versionNo, title, pageStart, pageEnd, section, chunkType, text,
                snippet, newScore);
    }
}
