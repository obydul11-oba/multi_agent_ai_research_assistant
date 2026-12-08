package ai.researchworkspace.knowledge.service;

import ai.researchworkspace.knowledge.domain.CitableSource;
import ai.researchworkspace.knowledge.domain.ContextFinding;
import ai.researchworkspace.knowledge.domain.DocumentAvailability;
import ai.researchworkspace.knowledge.domain.Passage;
import ai.researchworkspace.knowledge.repository.FindingRepository;
import ai.researchworkspace.knowledge.repository.KnowledgeRepository;
import ai.researchworkspace.knowledge.repository.SourceRepository;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/** Knowledge facts other modules may ask for. Callers have already checked project access. */
@Service
public class KnowledgeQueries {
    private final KnowledgeRepository knowledge;
    private final FindingRepository findings;
    private final SourceRepository sources;

    public KnowledgeQueries(KnowledgeRepository knowledge, FindingRepository findings, SourceRepository sources) {
        this.knowledge = knowledge;
        this.findings = findings;
        this.sources = sources;
    }

    /** Sources agents may cite (not excluded, not duplicates), INCLUDED first; at most {@code limit}. */
    public List<CitableSource> citableSources(UUID projectId, int limit) {
        return sources.citable(projectId, limit);
    }

    /** The ids among {@code ids} that are sources of the project. */
    public Set<UUID> sourcesInProject(UUID projectId, Collection<UUID> ids) {
        return sources.existing(projectId, ids);
    }

    /** Findings with review status APPROVED (prerequisite APPROVED_FINDINGS). */
    public long approvedFindings(UUID projectId) {
        return knowledge.approvedFindings(projectId);
    }

    /** Chunk ids from {@code chunkIds} that belong to the project (Ch.11.11 result validation). */
    public Set<UUID> chunksInProject(UUID projectId, Collection<UUID> chunkIds) {
        return knowledge.chunksInProject(projectId, chunkIds);
    }

    /**
     * Authorised retrieval for an execution (Ch.15.9, Ch.19.4): each query is searched separately and the result lists
     * are fused by reciprocal rank, so passages that answer several queries rank first. The caller fixes the project
     * and the document scope; nothing here comes from the model.
     *
     * @param embeddings one query vector per query (same order) or null for lexical-only search
     */
    public List<Passage> search(UUID projectId, Collection<UUID> documentIds, Collection<String> chunkTypes,
                                List<String> queries, List<List<Double>> embeddings, String embeddingModel,
                                int limit) {
        Map<UUID, Passage> byId = new HashMap<>();
        Map<UUID, Double> score = new LinkedHashMap<>();
        for (int i = 0; i < queries.size(); i++) {
            String vector = embeddings == null ? null : toVector(embeddings.get(i));
            List<Passage> hits = knowledge.search(projectId, documentIds, chunkTypes, queries.get(i), vector,
                    embeddingModel, limit);
            for (int rank = 0; rank < hits.size(); rank++) {
                Passage p = hits.get(rank);
                byId.putIfAbsent(p.chunkId(), p);
                score.merge(p.chunkId(), 1.0 / (60 + rank + 1), Double::sum);
            }
        }
        List<Passage> out = new ArrayList<>();
        score.entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()).limit(limit)
                .forEach(e -> out.add(byId.get(e.getKey()).withScore(e.getValue())));
        return out;
    }

    /** Documents of the scope that retrieval cannot read (Ch.8.2 {@code omittedDocuments}). */
    /** Titles of the project's documents (source title, else filename), for rendering outputs. */
    public Map<UUID, String> documentTitles(UUID projectId, Collection<UUID> documentIds) {
        return knowledge.documentTitles(projectId, documentIds);
    }

    /** One document's chunks in reading order, for the runtime's document tools (Ch.16.2 pdf_reader). */
    public List<Passage> documentChunks(UUID projectId, UUID documentId, Integer pageFrom, Integer pageTo,
                                        Collection<String> chunkTypes, int limit) {
        return knowledge.documentChunks(projectId, documentId, pageFrom, pageTo, chunkTypes, limit);
    }

    public List<DocumentAvailability> unavailableDocuments(UUID projectId, Collection<UUID> documentIds) {
        return knowledge.unavailable(projectId, documentIds);
    }

    /** APPROVED findings for an execution's context, SUPPORTED first (Ch.8.2, Ch.15.2). */
    public List<ContextFinding> approvedFindingsForContext(UUID projectId, int limit) {
        return findings.approvedForContext(projectId, limit);
    }

    static String toVector(List<Double> v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.size(); i++) {
            sb.append(i == 0 ? "" : ",").append(v.get(i));
        }
        return sb.append("]").toString();
    }
}
