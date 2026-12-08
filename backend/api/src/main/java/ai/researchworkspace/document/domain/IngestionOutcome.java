package ai.researchworkspace.document.domain;

import java.util.List;
import java.util.Map;

/**
 * The worker's final report (Ch.19.4 "activate or fail").
 *
 * @param outcome   READY, PARTIAL or FAILED
 * @param retryable for FAILED: whether another attempt may succeed (transient); false for a rejected file
 * @param metadata  extracted title, authors, year, venue, doi, abstract (Ch.22.1 Metadata; stays UNVERIFIED)
 */
public record IngestionOutcome(String outcome, Integer pageCount, Integer chunkCount, String embeddingModel,
                               String pipelineVersion, List<String> warnings, Map<String, Object> qualityReport,
                               Map<String, Object> metadata, String errorCode, String message, boolean retryable) {
    public static final String READY = "READY";
    public static final String PARTIAL = "PARTIAL";
    public static final String FAILED = "FAILED";
}
