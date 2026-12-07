package ai.researchworkspace.project.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A user note (data dictionary p.71). Agents may read it only while {@code visibleToAgents} is true (FR-14).
 * {@code messageRefId} pins one conversation message into project knowledge (Ch.15.2).
 */
public record Note(
        UUID id,
        UUID projectId,
        UUID authorId,
        String title,
        String body,
        boolean visibleToAgents,
        UUID messageRefId,
        Instant createdAt,
        Instant updatedAt) {

    public static final int TITLE_MAX = 200;
    public static final int BODY_MAX = 20_000;
}
