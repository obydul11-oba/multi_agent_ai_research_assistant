package ai.researchworkspace.document.domain;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Upload limits and URL lifetimes (prefix {@code rw.documents}; Ch.20.10, Ch.22.1, Ch.27.1).
 *
 * @param maxPerProject      documents per project, deleted ones excluded (quota; the blueprint names no number)
 * @param maxBytesPerProject bytes of all versions and pending uploads in a project (quota)
 * @param uploadUrlTtl       presigned PUT lifetime (Ch.20.10: 600 s)
 * @param contentUrlTtl      presigned GET lifetime (Ch.20.10: 300 s)
 * @param pendingRetention   how long an upload may stay incomplete before it is purged (Ch.27.1: 24 h)
 */
@ConfigurationProperties("rw.documents")
public record DocumentLimits(Integer maxPerProject, Long maxBytesPerProject, Duration uploadUrlTtl,
                             Duration contentUrlTtl, Duration pendingRetention) {
    /** Ch.20.10 / Ch.22.1: up to 50 MB per file. */
    public static final long MAX_FILE_BYTES = 50L * 1024 * 1024;

    public DocumentLimits {
        maxPerProject = maxPerProject == null ? 500 : maxPerProject;
        maxBytesPerProject = maxBytesPerProject == null ? 5L * 1024 * 1024 * 1024 : maxBytesPerProject;
        uploadUrlTtl = uploadUrlTtl == null ? Duration.ofSeconds(600) : uploadUrlTtl;
        contentUrlTtl = contentUrlTtl == null ? Duration.ofSeconds(300) : contentUrlTtl;
        pendingRetention = pendingRetention == null ? Duration.ofHours(24) : pendingRetention;
    }
}
