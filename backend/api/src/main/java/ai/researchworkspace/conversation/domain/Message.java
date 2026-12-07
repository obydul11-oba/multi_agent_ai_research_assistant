package ai.researchworkspace.conversation.domain;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/** One message of a conversation, ordered by {@code seq}. */
public record Message(UUID id, UUID conversationId, long seq, AuthorType authorType, UUID authorUserId,
                      String content, List<Map<String, Object>> attachments, UUID executionId, Instant createdAt) {
    public static final int CONTENT_MAX = 10_000;
    public static final int ATTACHMENTS_MAX = 30;

    public enum AuthorType { USER, AGENT, SYSTEM }
}
