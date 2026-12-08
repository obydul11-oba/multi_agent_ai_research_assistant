package ai.researchworkspace.knowledge.domain;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A finding's evidence as the evidence drawer shows it (blueprint Ch.24.1, Ch.24.6, Ch.20.11): the quote with its
 * hash, page and section, the verdicts, and where it came from. {@code documentId}/{@code versionNo} are null once the
 * document was deleted (the evidence then points at the source only, Ch.17.8); {@code current} says whether the cited
 * chunk is still part of the document's current version.
 */
public record Evidence(UUID id, UUID chunkId, UUID sourceId, String relation, String quote, String quoteSha256,
                       Integer pageNumber, String section, boolean quoteLocated, String supportVerdict,
                       Map<String, Object> verifier, UUID documentId, Integer versionNo, boolean current,
                       String title, List<String> authors, Integer year, String doi, String url,
                       String verificationStatus) {
    public static final String SUPPORTS = "SUPPORTS";
    public static final String CONTRADICTS = "CONTRADICTS";
    public static final String CONTEXT = "CONTEXT";
    public static final Set<String> RELATIONS = Set.of(SUPPORTS, CONTRADICTS, CONTEXT);

    public static final String UNCHECKED = "UNCHECKED";
    public static final Set<String> VERDICTS = Set.of("SUPPORTS", "PARTIAL", "CONTRADICTS", "NOT_ADDRESSED", UNCHECKED);
}
