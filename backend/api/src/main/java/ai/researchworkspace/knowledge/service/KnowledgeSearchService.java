package ai.researchworkspace.knowledge.service;

import ai.researchworkspace.agent.domain.Embeddings;
import ai.researchworkspace.agent.repository.AgentRuntimeClient;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.knowledge.domain.Passage;
import ai.researchworkspace.knowledge.domain.SearchHit;
import ai.researchworkspace.knowledge.repository.FindingRepository;
import ai.researchworkspace.knowledge.repository.KnowledgeRepository;
import ai.researchworkspace.project.domain.NoteHit;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.NoteService;
import ai.researchworkspace.project.service.ProjectAccess;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;

/**
 * Project knowledge search for users (blueprint Ch.20.11 {@code POST /knowledge/search}, FR-10): passages by hybrid
 * search, findings and notes by full text. Each type is ranked on its own and the lists are fused by reciprocal rank.
 * If the embedding model cannot be reached, passages are ranked lexically and the answer says {@code degraded}.
 */
@Service
public class KnowledgeSearchService {
    public static final int QUERY_MIN = 2;
    public static final int QUERY_MAX = 500;
    public static final int LIMIT_MAX = 50;

    public record Result(List<SearchHit> items, boolean degraded, String embeddingModel) {}

    private final KnowledgeRepository knowledge;
    private final FindingRepository findings;
    private final NoteService notes;
    private final ProjectAccess access;
    private final AgentRuntimeClient runtime;

    public KnowledgeSearchService(KnowledgeRepository knowledge, FindingRepository findings, NoteService notes,
                                  ProjectAccess access, AgentRuntimeClient runtime) {
        this.knowledge = knowledge;
        this.findings = findings;
        this.notes = notes;
        this.access = access;
        this.runtime = runtime;
    }

    public Result search(UUID userId, UUID projectId, String query, List<String> types, Integer limit) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        String q = query == null ? "" : query.strip();
        if (q.length() < QUERY_MIN || q.length() > QUERY_MAX) {
            throw ApiException.badRequest("query must be " + QUERY_MIN + "-" + QUERY_MAX + " characters");
        }
        int n = limit == null ? 10 : limit;
        if (n < 1 || n > LIMIT_MAX) {
            throw ApiException.badRequest("limit must be 1-" + LIMIT_MAX);
        }
        Set<String> wanted = new LinkedHashSet<>(types == null || types.isEmpty() ? List.of(SearchHit.PASSAGE,
                SearchHit.FINDING, SearchHit.NOTE) : types);
        if (!SearchHit.TYPES.containsAll(wanted)) {
            throw ApiException.badRequest("types must be among " + SearchHit.TYPES);
        }
        List<List<SearchHit>> ranked = new ArrayList<>();
        boolean degraded = false;
        String model = null;
        if (wanted.contains(SearchHit.PASSAGE)) {
            Optional<Embeddings> e = runtime.embed(List.of(q));
            degraded = e.isEmpty();
            model = e.map(Embeddings::model).orElse(null);
            String vector = e.map(x -> KnowledgeQueries.toVector(x.vectors().getFirst())).orElse(null);
            ranked.add(knowledge.search(projectId, null, null, q, vector, model, n).stream()
                    .map(KnowledgeSearchService::hit).toList());
        }
        String tsquery = wanted.contains(SearchHit.FINDING) || wanted.contains(SearchHit.NOTE)
                ? knowledge.orQuery(q) : null;
        if (tsquery != null && wanted.contains(SearchHit.FINDING)) {
            ranked.add(findings.search(projectId, tsquery, n));
        }
        if (tsquery != null && wanted.contains(SearchHit.NOTE)) {
            ranked.add(notes.search(projectId, tsquery, n).stream().map(KnowledgeSearchService::hit).toList());
        }
        return new Result(fuse(ranked, n), degraded, model);
    }

    /** Reciprocal-rank fusion across the per-type lists (score = 1 / (60 + rank)), best first. */
    static List<SearchHit> fuse(List<List<SearchHit>> lists, int limit) {
        List<SearchHit> all = new ArrayList<>();
        for (List<SearchHit> list : lists) {
            for (int rank = 0; rank < list.size(); rank++) {
                SearchHit h = list.get(rank);
                all.add(new SearchHit(h.type(), h.id(), h.title(), h.snippet(), 1.0 / (60 + rank + 1), h.documentId(),
                        h.chunkId(), h.pageStart(), h.section(), h.findingType(), h.reviewStatus(), h.stale()));
            }
        }
        all.sort(Comparator.comparingDouble(SearchHit::score).reversed().thenComparing(SearchHit::type));
        return all.size() > limit ? all.subList(0, limit) : all;
    }

    private static SearchHit hit(Passage p) {
        return new SearchHit(SearchHit.PASSAGE, p.chunkId(), p.title(), p.snippet(), p.score(), p.documentId(),
                p.chunkId(), p.pageStart(), p.section(), null, null, null);
    }

    private static SearchHit hit(NoteHit n) {
        return new SearchHit(SearchHit.NOTE, n.id(), n.title(), n.snippet(), n.rank(), null, null, null, null, null,
                null, null);
    }
}
