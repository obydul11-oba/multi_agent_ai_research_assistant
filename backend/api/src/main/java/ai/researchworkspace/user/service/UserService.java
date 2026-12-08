package ai.researchworkspace.user.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.user.domain.Preferences;
import ai.researchworkspace.user.domain.User;
import ai.researchworkspace.user.repository.UserRepository;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/** Profiles and preferences (blueprint Ch.7.1 "user" module). */
@Service
public class UserService {
    private final UserRepository users;

    public UserService(UserRepository users) {
        this.users = users;
    }

    /** Creates an ACTIVE user; empty when the email is taken. Password must already be hashed. */
    @Transactional
    public Optional<User> create(String email, String passwordHash, String displayName) {
        return users.insert(email, passwordHash, displayName);
    }

    @Transactional(readOnly = true)
    public Optional<User> findByEmail(String email) {
        return users.findByEmail(email);
    }

    @Transactional(readOnly = true)
    public User get(UUID id) {
        return users.findById(id).orElseThrow(() -> ApiException.notFound("User not found"));
    }

    /** True only while the account exists and is ACTIVE; used on every request so disabling is immediate. */
    @Transactional(readOnly = true)
    public boolean isActive(UUID id) {
        return users.findStatus(id).map(s -> s == User.UserStatus.ACTIVE).orElse(false);
    }

    /**
     * Updates display name and/or preferences. {@code null} arguments leave the field unchanged; preference values
     * of {@code null} remove that key.
     */
    @Transactional
    public User updateProfile(UUID id, String displayName, Map<String, Object> preferencesPatch) {
        User current = get(id);
        String name = displayName == null ? current.displayName() : displayName.strip();
        if (name.isEmpty() || name.length() > 100) {
            throw ApiException.badRequest("displayName must be 1-100 characters");
        }
        Map<String, Object> prefs = Preferences.merge(current.preferences(), preferencesPatch);
        return users.updateProfile(id, name, prefs).orElseThrow(() -> ApiException.notFound("User not found"));
    }

    /**
     * ADR-012 / Ch.25.1: a session is honoured only while the account is ACTIVE and was established after the last
     * credential change (a password reset ends every earlier session).
     */
    @Transactional(readOnly = true)
    public boolean sessionAllowed(UUID id, java.time.Instant loginAt) {
        return users.findSessionState(id)
                .filter(s -> s.status() == User.UserStatus.ACTIVE)
                .map(s -> s.credentialsChangedAt() == null
                        || (loginAt != null && !loginAt.isBefore(s.credentialsChangedAt())))
                .orElse(false);
    }

    @Transactional
    public void replacePasswordHash(UUID id, String passwordHash) {
        users.updatePasswordHash(id, passwordHash);
    }
}
