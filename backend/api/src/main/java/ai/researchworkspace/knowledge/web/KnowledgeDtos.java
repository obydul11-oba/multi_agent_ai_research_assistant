package ai.researchworkspace.knowledge.web;

import ai.researchworkspace.knowledge.domain.Evidence;
import ai.researchworkspace.knowledge.domain.Finding;
import ai.researchworkspace.knowledge.domain.SearchHit;
import ai.researchworkspace.knowledge.domain.Source;
import ai.researchworkspace.knowledge.service.FindingService;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.Instant;
import java.util.List;
import java.util.UUID;

/** Request and response bodies of the Knowledge Hub API (blueprint Ch.20.11). */
final class KnowledgeDtos {

    record PageResponse<T>(List<T> items, String nextCursor) {}

    // ---- findings -----------------------------------------------------------------------------------------------

    record FindingView(UUID findingId, String findingType, String category, String statement, String reviewStatus,
                       boolean stale, long version, UUID executionId, UUID createdBy, UUID supersedesId,
                       UUID reviewedBy, Instant reviewedAt, String reviewNote, boolean contradiction,
                       boolean unverifiedAcknowledged, Instant createdAt) {
        static FindingView of(Finding f) {
            return new FindingView(f.id(), f.findingType(), f.category(), f.statement(), f.reviewStatus(), f.stale(),
                    f.version(), f.executionId(), f.createdBy(), f.supersedesId(), f.reviewedBy(), f.reviewedAt(),
                    f.reviewNote(), Boolean.TRUE.equals(f.attributes().get("contradiction")),
                    Boolean.TRUE.equals(f.attributes().get("unverifiedAcknowledged")), f.createdAt());
        }
    }

    record EvidenceView(UUID evidenceId, UUID documentId, Integer versionNo, boolean current, UUID chunkId,
                        UUID sourceId, String title, List<String> authors, Integer year, String doi, String url,
                        String verificationStatus, Integer page, String section, String quote, String quoteSha256,
                        boolean quoteLocated, String relation, String supportVerdict) {
        static EvidenceView of(Evidence e) {
            return new EvidenceView(e.id(), e.documentId(), e.versionNo(), e.current(), e.chunkId(), e.sourceId(),
                    e.title(), e.authors(), e.year(), e.doi(), e.url(), e.verificationStatus(), e.pageNumber(),
                    e.section(), e.quote(), e.quoteSha256(), e.quoteLocated(), e.relation(), e.supportVerdict());
        }
    }

    record FindingDetailView(UUID findingId, String findingType, String category, String statement,
                             String reviewStatus, boolean stale, long version, UUID executionId, UUID supersedesId,
                             UUID reviewedBy, Instant reviewedAt, String reviewNote, boolean contradiction,
                             boolean unverifiedAcknowledged, String proposedType, String downgradeReason,
                             Instant createdAt, List<EvidenceView> evidence) {
        static FindingDetailView of(FindingService.Detail d) {
            Finding f = d.finding();
            return new FindingDetailView(f.id(), f.findingType(), f.category(), f.statement(), f.reviewStatus(),
                    f.stale(), f.version(), f.executionId(), f.supersedesId(), f.reviewedBy(), f.reviewedAt(),
                    f.reviewNote(), Boolean.TRUE.equals(f.attributes().get("contradiction")),
                    Boolean.TRUE.equals(f.attributes().get("unverifiedAcknowledged")),
                    (String) f.attributes().get("proposedType"), (String) f.attributes().get("downgradeReason"),
                    f.createdAt(), d.evidence().stream().map(EvidenceView::of).toList());
        }
    }

    record ApproveRequest(@NotNull Long version, @Size(max = Finding.NOTE_MAX) String note,
                          Boolean acknowledgeUnverified) {}

    record RejectRequest(@NotNull Long version, @Size(max = Finding.NOTE_MAX) String note) {}

    record ReviseRequest(@NotNull Long version, @NotNull @Size(min = 5, max = Finding.STATEMENT_MAX) String statement,
                         @Size(max = 100) String category, @Size(max = Finding.NOTE_MAX) String note) {}

    record ReviewResponse(UUID findingId, String reviewStatus, long version) {
        static ReviewResponse of(Finding f) {
            return new ReviewResponse(f.id(), f.reviewStatus(), f.version());
        }
    }

    record BulkApproveRequest(@NotNull @Size(min = 1, max = FindingService.BULK_MAX) List<FindingService.BulkItem> items,
                              @Size(max = Finding.NOTE_MAX) String note) {}

    record BulkApproveResponse(List<ReviewResponse> items) {}

    // ---- sources ------------------------------------------------------------------------------------------------

    record SourceView(UUID sourceId, String sourceType, String title, List<String> authors, Integer year,
                      String venue, String doi, String url, String verificationStatus, String inclusion,
                      UUID duplicateOfId, String mergeStatus, String origin, String abstractText,
                      String relevanceReason, String accessStatus, Instant createdAt) {
        static SourceView of(Source s) {
            return new SourceView(s.id(), s.sourceType(), s.title(), s.authors(), s.year(), s.venue(), s.doi(),
                    s.url(), s.verificationStatus(), s.inclusion(), s.duplicateOfId(), s.mergeStatus(),
                    meta(s, "origin"),
                    meta(s, "abstract"), meta(s, "relevanceReason"), meta(s, "accessStatus"), s.createdAt());
        }

        private static String meta(Source s, String key) {
            return s.metadata().get(key) instanceof String v ? v : null;
        }
    }

    record SourcePatch(@NotNull String inclusion) {}

    /** CONFIRM or DISMISS a merge proposal. */
    record MergeDecision(@NotNull String decision) {}

    // ---- search -------------------------------------------------------------------------------------------------

    record SearchRequest(@NotNull @Size(min = 2, max = 500) String query, List<String> types, Integer limit) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record SearchItem(String type, UUID documentId, UUID chunkId, Integer pageStart, String section, UUID findingId,
                      String findingType, String reviewStatus, Boolean stale, UUID noteId, String title,
                      String snippet, double score) {
        static SearchItem of(SearchHit h) {
            return switch (h.type()) {
                case SearchHit.PASSAGE -> new SearchItem(h.type(), h.documentId(), h.chunkId(), h.pageStart(),
                        h.section(), null, null, null, null, null, h.title(), h.snippet(), h.score());
                case SearchHit.FINDING -> new SearchItem(h.type(), null, null, null, null, h.id(), h.findingType(),
                        h.reviewStatus(), h.stale(), null, h.title(), h.snippet(), h.score());
                default -> new SearchItem(h.type(), null, null, null, null, null, null, null, null, h.id(),
                        h.title(), h.snippet(), h.score());
            };
        }
    }

    @JsonInclude(JsonInclude.Include.ALWAYS)
    record SearchResponse(List<SearchItem> items, boolean degraded, String embeddingModel) {}

    private KnowledgeDtos() {}
}
