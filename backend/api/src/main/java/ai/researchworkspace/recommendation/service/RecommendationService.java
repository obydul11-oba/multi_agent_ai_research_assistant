package ai.researchworkspace.recommendation.service;

import ai.researchworkspace.data.service.DataFileService;
import ai.researchworkspace.agent.domain.AgentView;
import ai.researchworkspace.agent.domain.IntentCall;
import ai.researchworkspace.agent.domain.Prerequisites;
import ai.researchworkspace.agent.domain.Vocabulary;
import ai.researchworkspace.agent.repository.AgentRuntimeClient;
import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.RateLimitedException;
import ai.researchworkspace.common.domain.RateLimiter;
import ai.researchworkspace.document.service.DocumentQueries;
import ai.researchworkspace.knowledge.service.KnowledgeQueries;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.ProjectAccess;
import ai.researchworkspace.project.service.ProjectService;
import ai.researchworkspace.recommendation.domain.AnalyzedIntent;
import ai.researchworkspace.recommendation.domain.Recommendation;
import ai.researchworkspace.recommendation.domain.RecommendationErrorCodes;
import ai.researchworkspace.recommendation.domain.RecommendationLimits;
import ai.researchworkspace.recommendation.domain.RecommendationPlanner;
import ai.researchworkspace.recommendation.domain.RecommendationRequest;
import ai.researchworkspace.recommendation.domain.RecommendationScorer;
import ai.researchworkspace.recommendation.repository.IntentRulesRepository;
import ai.researchworkspace.recommendation.repository.RecommendationRepository;
import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Workflow B (blueprint Ch.10, Ch.20.6, Ch.27.2): authorise and rate limit, load enabled agents and project counts,
 * get the intent (analyzer, or the rules when it fails within 8 s), filter, score, check prerequisites, explain,
 * store. Nothing is executed: the user's confirmation on the next screen calls the execution endpoint.
 */
@Service
public class RecommendationService {
    static final String USAGE_PURPOSE = "intent";

    public record Details(RecommendationRequest request, List<Recommendation> items) {}

    private final ProjectAccess access;
    private final ProjectService projects;
    private final AgentCatalogService catalog;
    private final DocumentQueries documents;
    private final KnowledgeQueries knowledge;
    private final AgentRuntimeClient runtime;
    private final IntentRulesRepository rules;
    private final RecommendationRepository recommendations;
    private final RateLimiter limiter;
    private final RecommendationLimits limits;
    private final TransactionTemplate tx;

    private final DataFileService dataFiles;

    public RecommendationService(ProjectAccess access, ProjectService projects, AgentCatalogService catalog,
                                 DocumentQueries documents, KnowledgeQueries knowledge, AgentRuntimeClient runtime,
                                 IntentRulesRepository rules, RecommendationRepository recommendations,
                                 RateLimiter limiter, RecommendationLimits limits,
                                 PlatformTransactionManager transactions, DataFileService dataFiles) {
        this.dataFiles = dataFiles;
        this.access = access;
        this.projects = projects;
        this.catalog = catalog;
        this.documents = documents;
        this.knowledge = knowledge;
        this.runtime = runtime;
        this.rules = rules;
        this.recommendations = recommendations;
        this.limiter = limiter;
        this.limits = limits;
        this.tx = new TransactionTemplate(transactions);
    }

    /**
     * Creates a request and its ranked recommendations. Out of scope (analyzer's judgement): the request is stored
     * without items and 422 OUT_OF_SCOPE carries the explanation and the {@code requestId}.
     */
    public Details create(UUID userId, UUID projectId, String requestText) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);   // first: outsiders learn nothing (404)
        String text = requestText == null ? "" : requestText.strip();
        if (text.length() < RecommendationLimits.TEXT_MIN || text.length() > RecommendationLimits.TEXT_MAX) {
            throw ApiException.badRequest("requestText must be " + RecommendationLimits.TEXT_MIN + "-"
                    + RecommendationLimits.TEXT_MAX + " characters");
        }
        var hit = limiter.hit("recommend:user:" + userId, limits.perUserPerHour(), Duration.ofHours(1));
        if (!hit.allowed()) {
            throw new RateLimitedException("Too many recommendation requests; try again later",
                    hit.retryAfterSeconds());
        }

        var details = projects.get(userId, projectId);
        var facts = new Prerequisites.ProjectFacts(documents.usableCount(projectId),
                knowledge.approvedFindings(projectId), projects.hasResearchTopic(projectId),
                dataFiles.readyCount(projectId));
        List<AgentView> agents = catalog.listEnabled();
        Vocabulary vocab = catalog.vocabulary();
        Set<String> ids = agents.stream().map(AgentView::agentId).collect(Collectors.toSet());

        // The model call happens outside any transaction (up to 8 s).
        Map<String, Object> context = new LinkedHashMap<>();
        context.put("researchTopic", details.project().researchTopic());
        context.put("domain", details.project().researchDomain());
        context.put("readyDocuments", facts.readyDocuments());
        context.put("approvedFindings", facts.approvedFindings());
        context.put("sources", details.counts().sources());
        var call = new IntentCall.Request(text, context, agents.stream()
                .map(a -> new IntentCall.AgentCard(a.agentId(), a.description(), a.capabilities(), a.taskTypes()))
                .toList());
        var answer = runtime.analyzeIntent(call);
        AnalyzedIntent intent = answer.map(r -> AnalyzedIntent.fromAnalyzer(r, vocab, ids))
                .orElseGet(() -> AnalyzedIntent.fromRules(rules.rules().analyse(text)));
        var plan = RecommendationPlanner.plan(intent, agents, facts, vocab);

        UUID requestId = UUID.randomUUID();
        Map<String, Object> stored = new LinkedHashMap<>(intent.intent());
        stored.put("relevance", intent.relevance());
        stored.put("rationales", intent.rationales());
        stored.put("intentSummary", plan.intentSummary());
        stored.put("suggestedOrder", plan.suggestedOrder());
        tx.executeWithoutResult(s -> {
            recommendations.insertRequest(requestId, projectId, userId, text, stored, intent.mode(),
                    RecommendationScorer.VERSION);
            for (var p : plan.items()) {
                recommendations.insertItem(projectId, requestId, p);
            }
            IntentCall.Usage usage = answer.map(IntentCall.Response::usage).orElse(null);
            if (usage != null && usage.provider() != null && usage.model() != null) {
                recommendations.insertUsage(userId, USAGE_PURPOSE, usage);
            }
        });
        if (!intent.inScope()) {
            String why = intent.outOfScopeReason() != null ? intent.outOfScopeReason()
                    : "The request does not ask for research work this workspace supports.";
            throw new ApiException(422, RecommendationErrorCodes.OUT_OF_SCOPE, why).with("requestId", requestId);
        }
        return load(projectId, requestId);
    }

    @Transactional(readOnly = true)
    public Details get(UUID userId, UUID projectId, UUID requestId) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        return load(projectId, requestId);
    }

    /** Records that the user rejected a suggestion (Ch.20.6); a decided item gives 409 ALREADY_DECIDED. */
    @Transactional
    public void dismiss(UUID userId, UUID projectId, UUID requestId, UUID itemId) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        String decision = recommendations.lockDecision(projectId, requestId, itemId)
                .orElseThrow(() -> ApiException.notFound("Recommendation not found"));
        if (!Recommendation.PENDING.equals(decision)) {
            throw ApiException.conflict(RecommendationErrorCodes.ALREADY_DECIDED,
                    "This recommendation was already " + decision.toLowerCase());
        }
        recommendations.dismiss(itemId);
    }

    private Details load(UUID projectId, UUID requestId) {
        RecommendationRequest r = recommendations.findRequest(projectId, requestId)
                .orElseThrow(() -> ApiException.notFound("Recommendation request not found"));
        return new Details(r, recommendations.items(requestId));
    }
}
