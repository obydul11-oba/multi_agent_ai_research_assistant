package ai.researchworkspace.knowledge.service;

import ai.researchworkspace.knowledge.domain.ChunkFacts;
import ai.researchworkspace.knowledge.domain.ClaimRules;
import ai.researchworkspace.knowledge.domain.Evidence;
import ai.researchworkspace.knowledge.domain.Finding;
import ai.researchworkspace.knowledge.domain.ProposedFinding;
import ai.researchworkspace.knowledge.domain.ProposedFinding.ProposedEvidence;
import ai.researchworkspace.knowledge.repository.FindingRepository;
import ai.researchworkspace.knowledge.repository.FindingRepository.NewEvidence;
import ai.researchworkspace.knowledge.repository.FindingRepository.NewFinding;
import ai.researchworkspace.knowledge.repository.KnowledgeRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * Writes the claims of a completed execution as PROPOSED findings with evidence (blueprint Ch.13.1 step 13, Ch.15.5,
 * Ch.24). Runs inside the completing transaction. Every quote is located again in its chunk (the Core does not take
 * the runtime's word for it), page and section come from the chunk, the quote is hashed, and Ch.24.2 is applied.
 */
@Service
public class FindingRecorder {
    private final FindingRepository findings;
    private final KnowledgeRepository knowledge;

    public FindingRecorder(FindingRepository findings, KnowledgeRepository knowledge) {
        this.findings = findings;
        this.knowledge = knowledge;
    }

    /** Returns the ids of the findings written, in claim order. */
    @Transactional(propagation = Propagation.MANDATORY)
    public List<UUID> recordProposed(UUID projectId, UUID executionId, List<ProposedFinding> claims) {
        Set<UUID> cited = claims.stream().flatMap(c -> c.evidence().stream()).map(ProposedEvidence::chunkId)
                .filter(Objects::nonNull).collect(Collectors.toSet());
        Map<UUID, ChunkFacts> chunks = knowledge.chunkFacts(projectId, cited);
        List<UUID> ids = new ArrayList<>();
        for (ProposedFinding claim : claims) {
            List<NewEvidence> rows = new ArrayList<>();
            List<String> locatedVerdicts = new ArrayList<>();
            for (ProposedEvidence e : claim.evidence()) {
                ChunkFacts chunk = e.chunkId() == null ? null : chunks.get(e.chunkId());
                if (chunk == null || e.quote() == null || e.quote().isBlank()) {
                    continue;
                }
                boolean located = ClaimRules.normalise(chunk.content()).contains(ClaimRules.normalise(e.quote()));
                String verdict = Evidence.VERDICTS.contains(e.supportVerdict()) ? e.supportVerdict()
                        : Evidence.UNCHECKED;
                if (located) {
                    locatedVerdicts.add(verdict);
                }
                rows.add(new NewEvidence(chunk.chunkId(), chunk.sourceId(), relation(claim.findingType(), verdict),
                        e.quote(), sha256(e.quote()), chunk.pageStart(), chunk.section(), located, verdict,
                        e.verifier()));
            }
            ClaimRules.Outcome outcome = ClaimRules.classify(claim.findingType(), !locatedVerdicts.isEmpty(),
                    locatedVerdicts);
            Map<String, Object> attributes = new LinkedHashMap<>(claim.attributes() == null ? Map.of()
                    : claim.attributes());
            if (!outcome.findingType().equals(claim.findingType())) {
                attributes.put("proposedType", claim.findingType());
                attributes.put("downgradeReason", outcome.reason());
            }
            if (outcome.contradiction()) {
                attributes.put("contradiction", true);
            }
            String statement = claim.statement().length() > Finding.STATEMENT_MAX
                    ? claim.statement().substring(0, Finding.STATEMENT_MAX) : claim.statement();
            UUID id = findings.insert(new NewFinding(projectId, executionId, null, outcome.findingType(),
                    claim.category(), statement, attributes, Finding.PROPOSED, null, null, null));
            for (NewEvidence row : rows) {
                findings.insertEvidence(projectId, id, row);
            }
            ids.add(id);
        }
        return ids;
    }

    /** CONTRADICTS evidence is recorded as such; an interpretation or hypothesis cites what it rests on (CONTEXT). */
    static String relation(String findingType, String verdict) {
        if ("CONTRADICTS".equals(verdict)) {
            return Evidence.CONTRADICTS;
        }
        return Finding.SUPPORTED.equals(findingType) || Finding.UNVERIFIED.equals(findingType)
                ? Evidence.SUPPORTS : Evidence.CONTEXT;
    }

    static String sha256(String text) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
