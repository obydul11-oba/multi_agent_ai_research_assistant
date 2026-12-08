package ai.researchworkspace.auth.repository;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Repository;

/** {@code auth_tokens} (V9): hashed single-use tokens for emailed links. Raw tokens are never stored. */
@Repository
public class AuthTokenRepository {
    public enum Purpose { VERIFY_EMAIL, RESET_PASSWORD }

    private final JdbcClient jdbc;

    public AuthTokenRepository(JdbcClient jdbc) {
        this.jdbc = jdbc;
    }

    /** Stores a new token and voids the user's earlier unused tokens of the same purpose. */
    public void issue(UUID userId, Purpose purpose, String tokenHash, Instant expiresAt) {
        jdbc.sql("UPDATE auth_tokens SET used_at = now() WHERE user_id = :u AND purpose = :p AND used_at IS NULL")
                .param("u", userId).param("p", purpose.name()).update();
        jdbc.sql("INSERT INTO auth_tokens (user_id, purpose, token_hash, expires_at) VALUES (:u, :p, :h, :e)")
                .param("u", userId).param("p", purpose.name()).param("h", tokenHash)
                .param("e", java.sql.Timestamp.from(expiresAt)).update();
    }

    /** The user of an unused, unexpired token, without using it. */
    public Optional<UUID> findValid(Purpose purpose, String tokenHash) {
        return jdbc.sql("""
                SELECT user_id FROM auth_tokens
                WHERE token_hash = :h AND purpose = :p AND used_at IS NULL AND expires_at > now()
                """).param("h", tokenHash).param("p", purpose.name()).query(UUID.class).optional();
    }

    /** Uses the token (single use, atomic); empty when it is unknown, used or expired. */
    public Optional<UUID> consume(Purpose purpose, String tokenHash) {
        return jdbc.sql("""
                UPDATE auth_tokens SET used_at = now()
                WHERE token_hash = :h AND purpose = :p AND used_at IS NULL AND expires_at > now()
                RETURNING user_id
                """).param("h", tokenHash).param("p", purpose.name()).query(UUID.class).optional();
    }

    /** Voids every unused token of the user and purpose (after a password reset, other reset links stop working). */
    public void voidAll(UUID userId, Purpose purpose) {
        jdbc.sql("UPDATE auth_tokens SET used_at = now() WHERE user_id = :u AND purpose = :p AND used_at IS NULL")
                .param("u", userId).param("p", purpose.name()).update();
    }

    /** Retention: removes tokens expired before {@code cutoff}. */
    public int deleteExpired(Instant cutoff) {
        return jdbc.sql("DELETE FROM auth_tokens WHERE expires_at < :c")
                .param("c", java.sql.Timestamp.from(cutoff)).update();
    }
}
