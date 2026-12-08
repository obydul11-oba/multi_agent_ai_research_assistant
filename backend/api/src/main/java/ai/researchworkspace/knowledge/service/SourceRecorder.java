package ai.researchworkspace.knowledge.service;

import ai.researchworkspace.knowledge.domain.DiscoveredSource;
import ai.researchworkspace.knowledge.domain.Source;
import ai.researchworkspace.knowledge.domain.TitleFingerprint;
import ai.researchworkspace.knowledge.repository.KnowledgeRepository;
import ai.researchworkspace.knowledge.repository.KnowledgeRepository.NewSource;
import ai.researchworkspace.knowledge.repository.KnowledgeRepository.SourceMatch;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.regex.Pattern;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.databind.json.JsonMapper;

/**
 * Writes the candidates of a completed discovery run as CANDIDATE sources (Ch.12.3); the user includes or excludes
 * them. Duplicates follow Ch.24.5: a DOI the project already holds is not added again; a record with the same title
 * fingerprint, first author and a year at most {@value #YEAR_SLACK} apart (a preprint and its published version) is
 * added as a merge proposal, {@code duplicate_of_id} pointing at the existing source, for the user to confirm. Runs
 * inside the completing transaction; values are sanitised here because the output is untrusted input.
 */
@Service
public class SourceRecorder {
    static final int YEAR_SLACK = 2;
    private static final Pattern DOI = Pattern.compile("10\\.\\d{4,9}/\\S{1,200}");
    private static final int MAX_SOURCES = 200;

    private final KnowledgeRepository knowledge;
    private final JsonMapper json;

    public SourceRecorder(KnowledgeRepository knowledge, JsonMapper json) {
        this.knowledge = knowledge;
        this.json = json;
    }

    /** What happened to the candidates: sources added, of which merge proposals, and DOIs already in the project. */
    public record Recorded(List<UUID> sourceIds, int duplicates, int alreadyPresent) {}

    @Transactional(propagation = Propagation.MANDATORY)
    public Recorded recordDiscovered(UUID projectId, UUID executionId, List<DiscoveredSource> candidates) {
        List<UUID> ids = new ArrayList<>();
        int duplicates = 0;
        int present = 0;
        for (DiscoveredSource c : candidates.stream().limit(MAX_SOURCES).toList()) {
            String title = Text.clean(c.title(), 500);
            if (title == null) {
                continue;
            }
            String doi = Text.clean(c.doi(), 250);
            doi = doi != null && DOI.matcher(doi.toLowerCase(Locale.ROOT)).matches()
                    ? doi.toLowerCase(Locale.ROOT) : null;
            if (doi != null && knowledge.sourceWithDoi(projectId, doi).isPresent()) {
                present++;
                continue;
            }
            List<String> authors = c.authors() == null ? List.of()
                    : c.authors().stream().limit(50).map(a -> Text.clean(a, 200)).filter(a -> a != null).toList();
            Integer year = c.year() != null && c.year() >= 1500 && c.year() <= 2100 ? c.year() : null;
            String fingerprint = TitleFingerprint.of(title);
            Optional<UUID> original = fingerprint.isEmpty() ? Optional.empty()
                    : knowledge.sourcesWithFingerprint(projectId, fingerprint).stream()
                    .filter(m -> sameWork(m, authors, year)).map(SourceMatch::id).findFirst();
            if (original.isPresent()) {
                duplicates++;
            }
            String status = Source.VERIFICATION_STATUSES.contains(c.verificationStatus()) ? c.verificationStatus()
                    : "UNVERIFIED";
            Map<String, Object> meta = new LinkedHashMap<>();
            meta.put("origin", "DISCOVERY");
            meta.put("provider", Text.clean(c.provider(), 50));
            meta.put("providerRecordId", Text.clean(c.providerRecordId(), 200));
            putIf(meta, "abstract", Text.clean(c.abstractText(), 5000));
            putIf(meta, "relevanceReason", Text.clean(c.relevanceReason(), 2000));
            meta.put("accessStatus", List.of("OPEN", "CLOSED").contains(c.accessStatus()) ? c.accessStatus()
                    : "UNKNOWN");
            Map<String, Object> verification = new LinkedHashMap<>();
            putIf(verification, "registry", Text.clean(c.registry(), 50));
            verification.put("mismatches", c.mismatches() == null ? List.of()
                    : c.mismatches().stream().limit(10).map(m -> Text.clean(m, 300)).filter(m -> m != null).toList());
            meta.put("verification", verification);
            Map<String, String> external = new LinkedHashMap<>();
            if (c.externalIds() != null) {
                c.externalIds().entrySet().stream().limit(20).forEach(e -> {
                    String k = Text.clean(e.getKey(), 50);
                    String v = Text.clean(e.getValue(), 300);
                    if (k != null && v != null) {
                        external.put(k, v);
                    }
                });
            }
            String url = Text.clean(c.url(), 2000);
            url = url != null && url.matches("(?i)https?://\\S+") ? url : null;
            ids.add(knowledge.insertDiscoveredSource(new NewSource(projectId, title, fingerprint,
                    json.writeValueAsString(authors), year, Text.clean(c.venue(), 300), doi, url,
                    json.writeValueAsString(external), json.writeValueAsString(meta), status,
                    "UNVERIFIED".equals(status) ? null : c.checkedAt(), executionId, original.orElse(null))));
        }
        return new Recorded(ids, duplicates, present);
    }

    /** Ch.24.5: same first author (family name) and years close enough for a preprint and its publication. */
    static boolean sameWork(SourceMatch existing, List<String> authors, Integer year) {
        String a = familyName(existing.firstAuthor());
        String b = familyName(authors.isEmpty() ? null : authors.getFirst());
        if (!a.equals(b)) {
            return false;
        }
        return existing.year() == null || year == null || Math.abs(existing.year() - year) <= YEAR_SLACK;
    }

    /** Last word of "Given Family", or the part before the comma of "Family, Given"; fingerprinted. */
    static String familyName(String author) {
        if (author == null || author.isBlank()) {
            return "";
        }
        if (author.contains(",")) {
            return TitleFingerprint.of(author.substring(0, author.indexOf(',')));
        }
        String[] parts = author.strip().split("\\s+");
        return TitleFingerprint.of(parts[parts.length - 1]);
    }

    private static void putIf(Map<String, Object> map, String key, Object value) {
        if (value != null) {
            map.put(key, value);
        }
    }

    /** Untrusted text: control characters removed, whitespace collapsed, length capped; blank is null. */
    static final class Text {
        private Text() {}

        static String clean(String s, int max) {
            if (s == null) {
                return null;
            }
            String t = s.replaceAll("[\\p{Cntrl}&&[^\\n]]", " ").replaceAll("\\s+", " ").strip();
            if (t.isEmpty()) {
                return null;
            }
            return t.length() > max ? t.substring(0, max) : t;
        }
    }
}
