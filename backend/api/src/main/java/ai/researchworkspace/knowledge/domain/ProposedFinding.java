package ai.researchworkspace.knowledge.domain;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A claim of a completed execution on its way into {@code research_findings} as PROPOSED (Ch.13.1 step 13). The
 * Knowledge Hub re-checks every quote against its chunk before storing it.
 */
public record ProposedFinding(String findingType, String category, String statement, Map<String, Object> attributes,
                              List<ProposedEvidence> evidence) {

    /** @param supportVerdict the runtime's entailment verdict (Ch.24.3), or UNCHECKED */
    public record ProposedEvidence(UUID chunkId, String quote, String supportVerdict, Map<String, Object> verifier) {}
}
