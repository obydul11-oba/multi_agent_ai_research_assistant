package ai.researchworkspace.common.domain;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/**
 * One security-relevant action for the append-only {@code audit_log} (blueprint Ch.25.1, data dictionary p.72).
 *
 * @param projectId nullable: some actions (login) are not project-scoped
 * @param traceId   nullable W3C trace id
 */
public record AuditEvent(
        ActorType actorType,
        String actorId,
        UUID projectId,
        String action,
        String targetType,
        String targetId,
        Outcome outcome,
        Map<String, Object> detail,
        String traceId) {

    public enum ActorType { USER, SERVICE, SYSTEM }

    public enum Outcome { ALLOWED, DENIED }

    public AuditEvent {
        Objects.requireNonNull(actorType, "actorType");
        requireText(actorId, "actorId");
        requireText(action, "action");
        requireText(targetType, "targetType");
        requireText(targetId, "targetId");
        Objects.requireNonNull(outcome, "outcome");
        detail = detail == null ? Map.of() : Map.copyOf(detail);
    }

    private static void requireText(String value, String name) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(name + " must not be blank");
        }
    }
}
