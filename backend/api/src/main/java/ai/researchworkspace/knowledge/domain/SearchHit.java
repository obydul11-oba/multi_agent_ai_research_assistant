package ai.researchworkspace.knowledge.domain;

import java.util.Set;
import java.util.UUID;

/**
 * One item of the project knowledge search (blueprint Ch.20.11, FR-10): a passage, a finding or a note. Fields that do
 * not apply to the type are null.
 */
public record SearchHit(String type, UUID id, String title, String snippet, double score,
                        UUID documentId, UUID chunkId, Integer pageStart, String section,
                        String findingType, String reviewStatus, Boolean stale) {
    public static final String PASSAGE = "PASSAGE";
    public static final String FINDING = "FINDING";
    public static final String NOTE = "NOTE";
    public static final Set<String> TYPES = Set.of(PASSAGE, FINDING, NOTE);
}
