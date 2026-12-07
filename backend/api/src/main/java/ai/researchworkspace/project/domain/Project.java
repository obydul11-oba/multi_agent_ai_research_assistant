package ai.researchworkspace.project.domain;

import java.time.Instant;
import java.util.UUID;

/**
 * A project as seen by one member: the {@code projects} row plus that member's {@link ProjectRole}.
 * The unit of isolation (data dictionary p.58).
 */
public record Project(
        UUID id,
        UUID ownerId,
        String name,
        String researchTopic,
        String researchDomain,
        String description,
        Status status,
        long version,
        Instant createdAt,
        Instant updatedAt,
        ProjectRole role) {

    public enum Status { ACTIVE, ARCHIVED, PENDING_DELETION }

    /** Field limits (Ch.20.4: name 1-200, topic up to 2,000). */
    public static final int NAME_MAX = 200;
    public static final int TOPIC_MAX = 2_000;
    public static final int DOMAIN_MAX = 200;
    public static final int DESCRIPTION_MAX = 10_000;
}
