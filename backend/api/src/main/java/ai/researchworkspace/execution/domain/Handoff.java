package ai.researchworkspace.execution.domain;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * A user-approved handoff proposal (blueprint Ch.14.3, Ch.20.8, Workflow E of Ch.27.5): an agent names a needed
 * capability, the Core suggests an enabled agent and keeps only valid input fields, and nothing runs until a user
 * accepts. The reason is agent-generated text.
 */
public record Handoff(UUID id, UUID projectId, UUID sourceExecutionId, String sourceAgentId, String neededCapability,
                      String suggestedAgentId, String reason, Map<String, Object> proposedInput, String status,
                      UUID targetExecutionId, UUID decidedBy, Instant decidedAt, Instant createdAt) {
    public static final String PROPOSED = "PROPOSED";
    public static final String ACCEPTED = "ACCEPTED";
    public static final String DECLINED = "DECLINED";
    public static final String EXPIRED = "EXPIRED";
    public static final Set<String> STATUSES = Set.of(PROPOSED, ACCEPTED, DECLINED, EXPIRED);

    /** Ch.14.3 rules. */
    public static final int MAX_PER_EXECUTION = 3;
    public static final int REASON_MAX = 500;
    public static final int CAPABILITY_MAX = 100;
    public static final Duration TTL = Duration.ofDays(14);

    public boolean expiredAt(Instant now) {
        return createdAt.plus(TTL).isBefore(now);
    }
}
