package ai.researchworkspace.document.domain;

import java.util.List;
import java.util.Map;

/** One chunk and its vector from the ingestion worker (Ch.19.4 "chunk and vector batch", Ch.22.3). */
public record ChunkInput(int ordinal, String chunkType, String sectionPath, int pageStart, int pageEnd,
                         String content, int tokenCount, Map<String, Object> locator, List<Double> embedding) {
    public static final java.util.Set<String> TYPES = java.util.Set.of("TEXT", "TABLE", "ABSTRACT", "CAPTION",
            "REFERENCE");
}
