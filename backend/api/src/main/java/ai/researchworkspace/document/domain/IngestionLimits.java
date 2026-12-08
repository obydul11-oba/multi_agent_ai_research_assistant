package ai.researchworkspace.document.domain;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Ingestion job limits (prefix {@code rw.ingestion}; Ch.22.1, Ch.19.7).
 *
 * @param lease          how long a claim holds the job; renewed by every progress call and chunk batch
 * @param maxAttempts    attempts before a transient failure becomes final
 * @param sourceUrlTtl   presigned GET of the PDF handed out at claim
 * @param extractUrlTtl  presigned PUT/GET of the saved extraction
 */
@ConfigurationProperties("rw.ingestion")
public record IngestionLimits(Duration lease, Integer maxAttempts, Duration sourceUrlTtl, Duration extractUrlTtl) {
    /** Ch.22.1 Validation: up to 500 pages. */
    public static final int MAX_PAGES = 500;
    /** Largest chunk batch per PUT. */
    public static final int MAX_BATCH = 100;
    /** Largest chunk text accepted (characters); chunks target 400-600 tokens (Ch.22.3), tables may be longer. */
    public static final int MAX_CHUNK_CHARS = 20_000;
    public static final int EMBEDDING_DIMENSIONS = 1024;

    public IngestionLimits {
        lease = lease == null ? Duration.ofSeconds(120) : lease;
        maxAttempts = maxAttempts == null ? 3 : maxAttempts;
        sourceUrlTtl = sourceUrlTtl == null ? Duration.ofMinutes(15) : sourceUrlTtl;
        extractUrlTtl = extractUrlTtl == null ? Duration.ofMinutes(60) : extractUrlTtl;
    }
}
