package ai.researchworkspace.execution.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.conversation.domain.ConversationContext;
import ai.researchworkspace.conversation.service.ConversationService;
import ai.researchworkspace.execution.domain.Attempt;
import ai.researchworkspace.execution.domain.Execution;
import ai.researchworkspace.execution.domain.ExecutionErrorCodes;
import ai.researchworkspace.execution.domain.ReusableOutput;
import ai.researchworkspace.execution.repository.ExecutionRepository;
import ai.researchworkspace.execution.service.GrantTokens.Grant;
import ai.researchworkspace.knowledge.domain.CitableSource;
import ai.researchworkspace.knowledge.domain.ContextFinding;
import ai.researchworkspace.knowledge.domain.DocumentAvailability;
import ai.researchworkspace.knowledge.service.KnowledgeQueries;
import ai.researchworkspace.project.domain.Note;
import ai.researchworkspace.project.domain.ProjectHeader;
import ai.researchworkspace.project.service.NoteService;
import ai.researchworkspace.project.service.ProjectService;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Project knowledge for a running execution (blueprint Ch.8.2 "Context assembly", Ch.15.2): the project header, notes
 * visible to agents, APPROVED findings, outputs approved for reuse, the conversation (rolling summary and recent
 * messages), the selected documents retrieval cannot read, and the sources agents may cite (U20, D92). The project and conversation come from the grant and the
 * execution row, never from the worker. Rejected, proposed and superseded findings and hidden notes are never offered.
 * The Core bounds each list; the runtime fits them to the token budgets.
 */
@Service
public class ExecutionContextService {
    public static final int NOTES = 20;
    public static final int FINDINGS = 100;
    public static final int OUTPUTS = 10;
    public static final int RECENT_MESSAGES = 6;
    public static final int PENDING_MESSAGES = 50;
    public static final int SOURCES = 200;

    public record Context(ProjectHeader project, List<Note> notes, List<ContextFinding> findings,
                          List<ReusableOutput> outputs, ConversationContext conversation,
                          List<DocumentAvailability> unavailableDocuments, List<CitableSource> sources) {}

    private final GrantTokens grants;
    private final ExecutionRepository executions;
    private final ProjectService projects;
    private final NoteService notes;
    private final KnowledgeQueries knowledge;
    private final ConversationService conversations;

    public ExecutionContextService(GrantTokens grants, ExecutionRepository executions, ProjectService projects,
                                   NoteService notes, KnowledgeQueries knowledge, ConversationService conversations) {
        this.grants = grants;
        this.executions = executions;
        this.projects = projects;
        this.notes = notes;
        this.knowledge = knowledge;
        this.conversations = conversations;
    }

    /** {@code GET /internal/v1/executions/{id}/context}; the grant's attempt must still be running. */
    @Transactional(readOnly = true)
    public Context context(String grantToken, UUID executionId) {
        Grant g = grants.verifyExecution(grantToken, executionId);
        Execution e = running(g, executionId, g.attemptNo());
        UUID p = g.projectId();
        ProjectHeader header = projects.header(p).orElseThrow(() -> ApiException.notFound("Project not found"));
        var scope = WorkerService.documentScope(e.input());
        return new Context(header, notes.visibleToAgents(p, NOTES), knowledge.approvedFindingsForContext(p, FINDINGS),
                executions.approvedOutputs(p, OUTPUTS),
                conversations.contextForExecution(e.conversationId(), RECENT_MESSAGES, PENDING_MESSAGES),
                scope == null ? List.of() : knowledge.unavailableDocuments(p, scope),
                knowledge.citableSources(p, SOURCES));
    }

    /**
     * {@code POST /internal/v1/executions/{id}/attempts/{n}/conversation-summary}: the runtime folded the pending
     * messages into the rolling summary (gap "who writes the summary", D-entry in PROGRESS.md). Returns whether it was
     * stored; a stale {@code throughSeq} is ignored, not an error.
     */
    @Transactional
    public boolean saveSummary(String grantToken, UUID executionId, int attemptNo, long throughSeq, String summary) {
        Grant g = grants.verify(grantToken, executionId, attemptNo);
        Execution e = running(g, executionId, attemptNo);
        if (summary == null || summary.isBlank() || throughSeq < 1) {
            throw ApiException.badRequest("summary must not be blank and throughSeq must be positive");
        }
        return conversations.saveSummary(e.conversationId(), throughSeq, summary.strip());
    }

    private Execution running(Grant g, UUID executionId, int attemptNo) {
        Execution e = executions.find(executionId).orElseThrow(() -> ApiException.notFound("Execution not found"));
        if (!e.projectId().equals(g.projectId())) {
            throw new ApiException(403, ExecutionErrorCodes.GRANT_INVALID, "grant project mismatch");
        }
        Attempt a = executions.attempt(executionId, attemptNo)
                .orElseThrow(() -> ApiException.notFound("No such attempt"));
        if (a.status() != Attempt.Status.RUNNING) {
            throw ApiException.conflict(ExecutionErrorCodes.ATTEMPT_SUPERSEDED, "This attempt is no longer current");
        }
        return e;
    }
}
