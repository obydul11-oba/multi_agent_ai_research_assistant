package ai.researchworkspace.knowledge.service;

import ai.researchworkspace.knowledge.domain.Source;
import ai.researchworkspace.knowledge.domain.TitleFingerprint;
import ai.researchworkspace.knowledge.repository.KnowledgeRepository;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.regex.Pattern;
import tools.jackson.databind.json.JsonMapper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

/**
 * What the document module needs from the Knowledge Hub, which owns sources, findings and evidence (Ch.7.1). Callers
 * have already checked project access; every method joins the caller's transaction.
 */
@Service
@Transactional(propagation = Propagation.MANDATORY)
public class DocumentKnowledge {
    private static final Pattern DOI = Pattern.compile("10\\.\\d{4,9}/\\S{1,200}");
    private static final int TITLE_MAX = 500;

    private final KnowledgeRepository knowledge;
    private final JsonMapper json;

    public DocumentKnowledge(KnowledgeRepository knowledge, JsonMapper json) {
        this.knowledge = knowledge;
        this.json = json;
    }

    /** Ch.22.4: a new current version makes findings that quote older versions stale. */
    public int newVersionCurrent(UUID projectId, UUID documentId, UUID currentVersionId) {
        return knowledge.markFindingsCitingOtherVersionsStale(projectId, documentId, currentVersionId);
    }

    /**
     * Ch.22.1 "Metadata": title, authors, year, venue, DOI and abstract found in the file go onto the uploaded paper's
     * source. When the worker checked the printed DOI against its registry (Ch.24.4), that result becomes the
     * source's verification status; otherwise it stays UNVERIFIED. Values are
     * sanitised here: the worker's extraction is untrusted input. A DOI another source already holds is kept only in
     * the metadata, because DOIs are unique per project.
     */
    public void enrichUploadedPaper(UUID projectId, UUID sourceId, Map<String, Object> extracted) {
        if (sourceId == null || extracted == null || extracted.isEmpty()) {
            return;
        }
        String title = text(extracted.get("title"), TITLE_MAX);
        List<String> authors = new ArrayList<>();
        if (extracted.get("authors") instanceof List<?> l) {
            l.stream().limit(50).map(a -> text(a, 200)).filter(a -> a != null).forEach(authors::add);
        }
        Integer year = extracted.get("year") instanceof Number n && n.intValue() >= 1500 && n.intValue() <= 2100
                ? n.intValue() : null;
        String venue = text(extracted.get("venue"), 300);
        String doi = text(extracted.get("doi"), 250);
        doi = doi != null && DOI.matcher(doi).matches() ? doi.toLowerCase(Locale.ROOT) : null;
        Map<String, Object> meta = new LinkedHashMap<>();
        String abstractText = text(extracted.get("abstract"), 5000);
        if (abstractText != null) {
            meta.put("abstract", abstractText);
        }
        if (doi != null && knowledge.doiTaken(projectId, sourceId, doi)) {
            meta.put("extractedDoi", doi);
            doi = null;
        }
        meta.put("extracted", true);
        knowledge.enrichUploadedPaper(projectId, sourceId, title, title == null ? null : TitleFingerprint.of(title),
                authors.isEmpty() ? null : json.writeValueAsString(authors), year, venue, doi,
                json.writeValueAsString(meta));
        if (doi != null && extracted.get("verification") instanceof Map<?, ?> v
                && v.get("status") instanceof String status && Source.VERIFICATION_STATUSES.contains(status)) {
            Map<String, Object> check = new LinkedHashMap<>();
            check.put("registry", text(v.get("registry"), 50));
            List<String> wrong = new ArrayList<>();
            if (v.get("mismatches") instanceof List<?> l) {
                l.stream().limit(10).map(m -> text(m, 300)).filter(m -> m != null).forEach(wrong::add);
            }
            check.put("mismatches", wrong);
            knowledge.verifyUploadedPaper(projectId, sourceId, doi, status,
                    json.writeValueAsString(Map.of("verification", check)));
        }
    }

    private static String text(Object value, int max) {
        if (!(value instanceof String s)) {
            return null;
        }
        String t = s.replaceAll("[\\p{Cntrl}&&[^\\n]]", " ").replaceAll("\\s+", " ").strip();
        if (t.isEmpty()) {
            return null;
        }
        return t.length() > max ? t.substring(0, max) : t;
    }

    /** The PAPER source an uploaded file is linked to; titled after the file until extraction finds the real one. */
    public UUID createUploadedPaper(UUID projectId, String title) {
        return knowledge.insertUploadedPaper(projectId, title, TitleFingerprint.of(title));
    }

    /** Findings that cite the document's passages (the {@code affectedFindings} of DELETE, Ch.20.10). */
    @Transactional(propagation = Propagation.SUPPORTS, readOnly = true)
    public int findingsCiting(UUID projectId, UUID documentId) {
        return knowledge.countFindingsCitingDocument(projectId, documentId);
    }

    /**
     * Before a document's chunks are deleted (Ch.17.8): first the citing findings become stale, then their evidence
     * keeps its quote but points at {@code sourceId} instead of a chunk. Returns the findings marked stale.
     */
    public int releaseDocument(UUID projectId, UUID documentId, UUID sourceId) {
        int stale = knowledge.markFindingsCitingDocumentStale(projectId, documentId);
        knowledge.detachEvidenceFromDocument(projectId, documentId, sourceId);
        return stale;
    }
}
