package ai.researchworkspace.user.repository;

import ai.researchworkspace.user.domain.User;
import ai.researchworkspace.user.domain.User.PlatformRole;
import ai.researchworkspace.user.domain.User.UserStatus;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

/**
 * Data layer for {@code users}. Explicit SQL rather than JPA because the table uses {@code citext} and {@code jsonb}
 * (see PROGRESS.md D8).
 */
@Repository
public class UserRepository {
    private static final String COLUMNS =
            "id, email, password_hash, display_name, platform_role, status, preferences, created_at, updated_at";
    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {};

    private final JdbcClient jdbc;
    private final JsonMapper json;

    public UserRepository(JdbcClient jdbc, JsonMapper json) {
        this.jdbc = jdbc;
        this.json = json;
    }

    /** Inserts a user; empty if the email is already registered (case-insensitive, citext). */
    public Optional<User> insert(String email, String passwordHash, String displayName) {
        return jdbc.sql("""
                INSERT INTO users (email, password_hash, display_name)
                VALUES (:email, :hash, :name)
                ON CONFLICT (email) DO NOTHING
                RETURNING %s
                """.formatted(COLUMNS))
                .param("email", email).param("hash", passwordHash).param("name", displayName)
                .query(this::map).optional();
    }

    public Optional<User> findById(UUID id) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM users WHERE id = :id")
                .param("id", id).query(this::map).optional();
    }

    public Optional<User> findByEmail(String email) {
        return jdbc.sql("SELECT " + COLUMNS + " FROM users WHERE email = :email")
                .param("email", email).query(this::map).optional();
    }

    public Optional<UserStatus> findStatus(UUID id) {
        return jdbc.sql("SELECT status FROM users WHERE id = :id")
                .param("id", id).query(String.class).optional().map(UserStatus::valueOf);
    }

    public Optional<User> updateProfile(UUID id, String displayName, Map<String, Object> preferences) {
        return jdbc.sql("""
                UPDATE users SET display_name = :name, preferences = cast(:prefs AS jsonb), updated_at = now()
                WHERE id = :id
                RETURNING %s
                """.formatted(COLUMNS))
                .param("id", id).param("name", displayName).param("prefs", json.writeValueAsString(preferences))
                .query(this::map).optional();
    }

    public void updatePasswordHash(UUID id, String passwordHash) {
        jdbc.sql("UPDATE users SET password_hash = :hash, updated_at = now() WHERE id = :id")
                .param("id", id).param("hash", passwordHash).update();
    }

    private User map(ResultSet rs, int row) throws SQLException {
        return new User(
                rs.getObject("id", UUID.class),
                rs.getString("email"),
                rs.getString("password_hash"),
                rs.getString("display_name"),
                PlatformRole.valueOf(rs.getString("platform_role")),
                UserStatus.valueOf(rs.getString("status")),
                json.readValue(rs.getString("preferences"), MAP),
                rs.getTimestamp("created_at").toInstant(),
                rs.getTimestamp("updated_at").toInstant());
    }
}
