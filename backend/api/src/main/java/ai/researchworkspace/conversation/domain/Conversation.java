package ai.researchworkspace.conversation.domain;

import java.time.Instant;
import java.util.UUID;

/** A thread with one agent (blueprint Ch.20.9). Visible only to its creator, inside a project they can access. */
public record Conversation(UUID id, UUID projectId, UUID createdBy, String agentId, String title, String summary,
                           long messageCount, Instant createdAt, Instant updatedAt) {
    public static final int TITLE_MAX = 200;
}
