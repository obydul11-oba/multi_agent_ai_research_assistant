package ai.researchworkspace.knowledge.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/** One row of {@code project_sources} (blueprint Ch.17, Ch.20.11, Ch.24.4). */
public record Source(UUID id, String sourceType, String title, List<String> authors, Integer year, String venue,
                     String doi, String url, String verificationStatus, String inclusion, UUID duplicateOfId,
                     Map<String, Object> metadata, Instant createdAt) {
    public static final Set<String> INCLUSIONS = Set.of("CANDIDATE", "INCLUDED", "EXCLUDED");
    public static final Set<String> VERIFICATION_STATUSES =
            Set.of("UNVERIFIED", "VERIFIED", "MISMATCH", "NOT_FOUND", "RETRACTED");
}
