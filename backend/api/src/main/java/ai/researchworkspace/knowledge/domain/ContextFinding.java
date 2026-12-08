package ai.researchworkspace.knowledge.domain;

import java.util.List;
import java.util.UUID;

/**
 * An APPROVED finding as an agent receives it (Ch.8.2 "Approved findings", Ch.15.6): the type is kept, stale items
 * are flagged, and up to two evidence quotes come along so the agent can see what it rests on.
 */
public record ContextFinding(UUID findingId, String findingType, String category, String statement, boolean stale,
                             boolean unverifiedAcknowledged, List<Quote> evidence) {

    public record Quote(UUID documentId, Integer page, String quote) {}
}
