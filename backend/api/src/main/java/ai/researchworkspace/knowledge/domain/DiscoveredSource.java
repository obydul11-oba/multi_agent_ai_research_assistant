package ai.researchworkspace.knowledge.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * A candidate source found by a discovery run (Ch.12.3), on its way into {@code project_sources} as CANDIDATE. Every
 * bibliographic field came from a tool record (the runtime enforces the governing rule); the verification fields are
 * the platform's own check of it (Ch.24.4), or UNVERIFIED when there was none.
 */
public record DiscoveredSource(String provider, String providerRecordId, String title, List<String> authors,
                               Integer year, String venue, String doi, String url, String abstractText,
                               Map<String, String> externalIds, String relevanceReason, String accessStatus,
                               String verificationStatus, String registry, List<String> mismatches,
                               Instant checkedAt) {}
