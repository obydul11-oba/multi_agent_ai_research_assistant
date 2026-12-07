package ai.researchworkspace.conversation.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.common.domain.Page;
import ai.researchworkspace.conversation.domain.Conversation;
import ai.researchworkspace.conversation.domain.Message;
import ai.researchworkspace.conversation.service.ConversationService;
import com.fasterxml.jackson.annotation.JsonInclude;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.net.URI;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Conversations API (blueprint Ch.20.9). */
@RestController
class ConversationController {
    record CreateConversationRequest(@NotBlank String agentId,
                                     @NotBlank @Size(max = Conversation.TITLE_MAX) String title) {}

    record Attachment(@NotNull UUID documentId) {}

    record PostMessageRequest(@NotBlank @Size(max = Message.CONTENT_MAX) String content,
                              @Size(max = Message.ATTACHMENTS_MAX) List<@Valid Attachment> attachments) {}

    @JsonInclude(JsonInclude.Include.NON_NULL)
    record ConversationResponse(UUID id, String agentId, String title, String summary, long messageCount,
                                Instant createdAt, Instant updatedAt) {
        static ConversationResponse of(Conversation c) {
            return new ConversationResponse(c.id(), c.agentId(), c.title(), c.summary(), c.messageCount(),
                    c.createdAt(), c.updatedAt());
        }
    }

    record MessageResponse(UUID id, long seq, String authorType, String content,
                           List<Map<String, Object>> attachments, UUID executionId, Instant createdAt) {
        static MessageResponse of(Message m) {
            return new MessageResponse(m.id(), m.seq(), m.authorType().name(), m.content(), m.attachments(),
                    m.executionId(), m.createdAt());
        }
    }

    record Created(UUID id, long seq) {}

    record PageResponse<T>(List<T> items, String nextCursor) {}

    private final ConversationService conversations;

    ConversationController(ConversationService conversations) {
        this.conversations = conversations;
    }

    @PostMapping("/api/v1/projects/{projectId}/conversations")
    ResponseEntity<ConversationResponse> create(@AuthenticationPrincipal AuthenticatedUser user,
                                                @PathVariable UUID projectId,
                                                @Valid @RequestBody CreateConversationRequest body) {
        Conversation c = conversations.create(user.id(), projectId, body.agentId(), body.title());
        return ResponseEntity.created(URI.create("/api/v1/conversations/" + c.id())).body(ConversationResponse.of(c));
    }

    @GetMapping("/api/v1/projects/{projectId}/conversations")
    PageResponse<ConversationResponse> list(@AuthenticationPrincipal AuthenticatedUser user,
                                            @PathVariable UUID projectId,
                                            @RequestParam(required = false) String cursor,
                                            @RequestParam(required = false) Integer limit) {
        Page<Conversation> page = conversations.listOwn(user.id(), projectId, cursor, limit);
        return new PageResponse<>(page.items().stream().map(ConversationResponse::of).toList(), page.nextCursor());
    }

    @GetMapping("/api/v1/conversations/{conversationId}")
    ConversationResponse get(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID conversationId) {
        return ConversationResponse.of(conversations.get(user.id(), conversationId));
    }

    @GetMapping("/api/v1/conversations/{conversationId}/messages")
    PageResponse<MessageResponse> messages(@AuthenticationPrincipal AuthenticatedUser user,
                                           @PathVariable UUID conversationId,
                                           @RequestParam(required = false) String cursor,
                                           @RequestParam(required = false) Integer limit) {
        Page<Message> page = conversations.messages(user.id(), conversationId, cursor, limit);
        return new PageResponse<>(page.items().stream().map(MessageResponse::of).toList(), page.nextCursor());
    }

    @PostMapping("/api/v1/conversations/{conversationId}/messages")
    ResponseEntity<Created> post(@AuthenticationPrincipal AuthenticatedUser user, @PathVariable UUID conversationId,
                                 @Valid @RequestBody PostMessageRequest body) {
        List<UUID> ids = body.attachments() == null ? List.of()
                : body.attachments().stream().map(Attachment::documentId).toList();
        Message m = conversations.post(user.id(), conversationId, body.content(), ids);
        return ResponseEntity.created(URI.create("/api/v1/conversations/" + conversationId + "/messages"))
                .body(new Created(m.id(), m.seq()));
    }
}
