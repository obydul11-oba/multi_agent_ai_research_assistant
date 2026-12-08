package ai.researchworkspace.document.domain;

import java.util.Set;

/**
 * Pipeline stages recorded in {@code ingestion_jobs.stage} (blueprint Ch.22.1). A retry restarts from the last stage
 * whose output was saved: the extraction (object storage) and the chunks already stored (by ordinal).
 */
public final class IngestionStage {
    public static final String VALIDATE = "VALIDATE";
    public static final String EXTRACT = "EXTRACT";
    public static final String CLEAN = "CLEAN";
    public static final String CHUNK = "CHUNK";
    public static final String EMBED = "EMBED";
    public static final String INDEX = "INDEX";
    public static final String DONE = "DONE";

    public static final Set<String> ALL = Set.of(VALIDATE, EXTRACT, CLEAN, CHUNK, EMBED, INDEX, DONE);

    private IngestionStage() {}
}
