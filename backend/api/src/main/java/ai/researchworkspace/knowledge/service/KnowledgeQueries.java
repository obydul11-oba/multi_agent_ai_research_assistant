package ai.researchworkspace.knowledge.service;

import ai.researchworkspace.knowledge.domain.Passage;
import ai.researchworkspace.knowledge.repository.KnowledgeRepository;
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

    public KnowledgeQueries(KnowledgeRepository knowledge) {
        this.knowledge = knowledge;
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
    public List<Passage> search(UUID projectId, Collection<UUID> documentIds, List<String> queries,
                                List<List<Double>> embeddings, String embeddingModel, int limit) {
        Map<UUID, Passage> byId = new HashMap<>();
        Map<UUID, Double> score = new LinkedHashMap<>();
        for (int i = 0; i < queries.size(); i++) {
            String vector = embeddings == null ? null : toVector(embeddings.get(i));
            List<Passage> hits = knowledge.search(projectId, documentIds, queries.get(i), vector, embeddingModel, limit);
            for (int rank = 0; rank < hits.size(); rank++) {
                Passage p = hits.get(rank);
                byId.putIfAbsent(p.chunkId(), p);
                score.merge(p.chunkId(), 1.0 / (60 + rank + 1), Double::sum);
            }
        }
        List<Passage> out = new ArrayList<>();
        score.entrySet().stream().sorted(Map.Entry.<UUID, Double>comparingByValue().reversed()).limit(limit)
                .forEach(e -> {
                    Passage p = byId.get(e.getKey());
                    out.add(new Passage(p.chunkId(), p.documentId(), p.title(), p.pageStart(), p.section(), p.text(),
                            e.getValue()));
                });
        return out;
    }

    private static String toVector(List<Double> v) {
        StringBuilder sb = new StringBuilder("[");
        for (int i = 0; i < v.size(); i++) {
            sb.append(i == 0 ? "" : ",").append(v.get(i));
        }
        return sb.append("]").toString();
    }
}
