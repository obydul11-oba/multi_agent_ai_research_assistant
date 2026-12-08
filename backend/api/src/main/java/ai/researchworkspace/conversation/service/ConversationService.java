package ai.researchworkspace.conversation.service;

import ai.researchworkspace.agent.service.AgentCatalogService;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.Cursor;
import ai.researchworkspace.common.domain.ErrorCodes;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.conversation.domain.Conversation;
import ai.researchworkspace.conversation.domain.ConversationContext;
import ai.researchworkspace.conversation.domain.Message;
import ai.researchworkspace.conversation.domain.SeqCursor;
import ai.researchworkspace.conversation.repository.ConversationRepository;
import ai.researchworkspace.document.service.DocumentQueries;
import ai.researchworkspace.project.domain.ProjectRole;
import ai.researchworkspace.project.service.ProjectAccess;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Conversations and messages (blueprint Ch.20.9). A thread belongs to one agent and is visible only to its creator,
 * and only while the creator still has access to the project; anyone else gets 404. Posting a message runs nothing:
 * the client then starts an execution that references the conversation.
 */
@Service
public class ConversationService {
    private final ConversationRepository conversations;
    private final ProjectAccess access;
    private final AgentCatalogService agents;
    private final DocumentQueries documents;

    public ConversationService(ConversationRepository conversations, ProjectAccess access, AgentCatalogService agents,
                               DocumentQueries documents) {
        this.conversations = conversations;
        this.access = access;
        this.agents = agents;
        this.documents = documents;
    }

    @Transactional
    public Conversation create(UUID userId, UUID projectId, String agentId, String title) {
        access.requireActive(userId, projectId, ProjectRole.EDITOR);
        String t = title == null ? "" : title.strip();
        if (t.isEmpty() || t.length() > Conversation.TITLE_MAX) {
            throw ApiException.badRequest("title must be 1-" + Conversation.TITLE_MAX + " characters");
        }
        requireEnabled(agentId);
        return conversations.insert(projectId, userId, agentId, t);
    }

    @Transactional(readOnly = true)
    public Page<Conversation> listOwn(UUID userId, UUID projectId, String cursor, Integer limit) {
        access.require(userId, projectId, ProjectRole.VIEWER);
        int size = Page.limit(limit);
        List<Conversation> rows = conversations.listOwn(projectId, userId, Cursor.decode(cursor), size);
        if (rows.size() <= size) {
            return new Page<>(rows, null);
        }
        List<Conversation> page = rows.subList(0, size);
        Conversation last = page.getLast();
        return new Page<>(page, new Cursor(last.updatedAt(), last.id()).encode());
    }

    @Transactional(readOnly = true)
    public Conversation get(UUID userId, UUID conversationId) {
        return own(userId, conversationId, ProjectRole.VIEWER, false);
    }

    @Transactional(readOnly = true)
    public Page<Message> messages(UUID userId, UUID conversationId, String cursor, Integer limit) {
        Conversation c = own(userId, conversationId, ProjectRole.VIEWER, false);
        int size = Page.limit(limit);
        List<Message> rows = conversations.messages(c.id(), SeqCursor.decode(cursor), size);
        if (rows.size() <= size) {
            return new Page<>(rows, null);
        }
        List<Message> page = rows.subList(0, size);
        return new Page<>(page, new SeqCursor(page.getLast().seq()).encode());
    }

    /** Stores a user message; attachments must be documents of the same project. */
    @Transactional
    public Message post(UUID userId, UUID conversationId, String content, List<UUID> attachmentIds) {
        Conversation c = own(userId, conversationId, ProjectRole.EDITOR, true);
        if (content == null || content.isBlank() || content.length() > Message.CONTENT_MAX) {
            throw ApiException.badRequest("content must be 1-" + Message.CONTENT_MAX + " characters");
        }
        Set<UUID> ids = new LinkedHashSet<>(attachmentIds == null ? List.of() : attachmentIds);
        if (ids.size() > Message.ATTACHMENTS_MAX) {
            throw ApiException.badRequest("at most " + Message.ATTACHMENTS_MAX + " attachments");
        }
        if (!documents.statuses(c.projectId(), ids).keySet().containsAll(ids)) {
            throw ApiException.badRequest("every attachment must be a document of this project");
        }
        List<Map<String, Object>> attachments = new ArrayList<>();
        ids.forEach(id -> attachments.add(Map.of("documentId", id.toString())));
        return conversations.append(c.projectId(), c.id(), Message.AuthorType.USER, userId, content, attachments,
                null);
    }

    /**
     * For the execution manager: the conversation must be the caller's own thread in this project (else 404) and be
     * with the same agent (else 400). The caller has already checked project access.
     */
    @Transactional(readOnly = true)
    public Conversation requireOwnThread(UUID userId, UUID projectId, UUID conversationId, String agentId) {
        Conversation c = conversations.find(conversationId)
                .filter(x -> x.projectId().equals(projectId) && x.createdBy().equals(userId))
                .orElseThrow(() -> ApiException.notFound("Conversation not found"));
        if (!c.agentId().equals(agentId)) {
            throw new ApiException(400, ErrorCodes.VALIDATION_FAILED,
                    "The conversation belongs to agent " + c.agentId());
        }
        return c;
    }

    /** Appends an agent or system message linked to an execution (Ch.13.1 step 15). Runs in the caller's transaction. */
    @Transactional
    public Message appendFromExecution(UUID projectId, UUID conversationId, Message.AuthorType author, String content,
                                       UUID executionId) {
        String text = content.length() > Message.CONTENT_MAX ? content.substring(0, Message.CONTENT_MAX) : content;
        return conversations.append(projectId, conversationId, author, null, text, List.of(), executionId);
    }

    /**
     * The conversation part of an execution's context (Ch.8.2): summary, the last {@code recent} messages verbatim,
     * and up to {@code pendingMax} older messages the summary does not cover yet. The caller has checked access.
     */
    @Transactional(readOnly = true)
    public ConversationContext contextForExecution(UUID conversationId, int recent, int pendingMax) {
        var summary = conversations.summary(conversationId)
                .orElseThrow(() -> ApiException.notFound("Conversation not found"));
        List<Message> last = conversations.lastMessages(conversationId, recent);
        long firstRecent = last.isEmpty() ? Long.MAX_VALUE : last.getFirst().seq();
        List<Message> pending = conversations.between(conversationId, summary.getValue(), firstRecent, pendingMax);
        return new ConversationContext(summary.getKey(), summary.getValue(), last, pending);
    }

    /**
     * Stores a rolling summary written by the runtime. Only moves forward; returns false if {@code throughSeq} is not
     * beyond the stored one (a concurrent run got there first) or past the last message.
     */
    @Transactional
    public boolean saveSummary(UUID conversationId, long throughSeq, String summary) {
        String text = summary.length() > ConversationContext.SUMMARY_MAX
                ? summary.substring(0, ConversationContext.SUMMARY_MAX) : summary;
        return conversations.saveSummary(conversationId, throughSeq, text);
    }

    private Conversation own(UUID userId, UUID conversationId, ProjectRole minimum, boolean write) {
        Conversation c = conversations.find(conversationId)
                .orElseThrow(() -> ApiException.notFound("Conversation not found"));
        try {
            if (write) {
                access.requireActive(userId, c.projectId(), minimum);
            } else {
                access.require(userId, c.projectId(), minimum);
            }
        } catch (ApiException e) {
            if (e.status() == 404) {
                throw ApiException.notFound("Conversation not found");
            }
            throw e;
        }
        if (!c.createdBy().equals(userId)) {
            throw ApiException.notFound("Conversation not found");
        }
        return c;
    }

    private void requireEnabled(String agentId) {
        try {
            agents.getEnabled(agentId);
        } catch (ApiException e) {
            throw ApiException.conflict("AGENT_UNAVAILABLE", "Agent is disabled or unknown");
        }
    }
}
