package ai.researchworkspace.user.domain;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/** A row of {@code users} (data dictionary p.57). The password hash never leaves the server. */
public record User(
        UUID id,
        String email,
        String passwordHash,
        String displayName,
        PlatformRole platformRole,
        UserStatus status,
        Map<String, Object> preferences,
        Instant createdAt,
        Instant updatedAt) {

    public enum PlatformRole { USER, ADMIN }

    public enum UserStatus { ACTIVE, DISABLED, DELETED }

    public User {
        preferences = preferences == null ? Map.of() : Map.copyOf(preferences);
    }

    public boolean active() {
        return status == UserStatus.ACTIVE;
    }
}
