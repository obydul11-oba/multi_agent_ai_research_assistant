package ai.researchworkspace.auth.service;

import ai.researchworkspace.auth.domain.AuthErrorCodes;
import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.domain.RateLimitedException;
import ai.researchworkspace.common.domain.RateLimiter;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.user.domain.User;
import ai.researchworkspace.user.service.UserService;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Duration;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;

/**
 * Registration and credential checks (blueprint Ch.20.3, Ch.25.1). Session handling is the presentation layer's
 * job; this class only decides who the caller is.
 *
 * <p>Rate limits: registration 10 per IP per hour; login 30 attempts per IP per 15 min; 5 failed logins per
 * account per 15 min, after which even a correct password gets 429 until the window ends.
 */
@Service
public class AuthService {
    static final int REGISTER_PER_IP = 10;
    static final Duration REGISTER_WINDOW = Duration.ofHours(1);
    static final int LOGIN_PER_IP = 30;
    static final int FAILURES_PER_ACCOUNT = 5;
    static final Duration LOGIN_WINDOW = Duration.ofMinutes(15);

    private final UserService users;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final RateLimiter limiter;
    private final AuditService audit;
    /** Hash checked when the email is unknown, so response time does not reveal whether an account exists. */
    private final String dummyHash;

    public AuthService(UserService users, PasswordEncoder encoder, PasswordPolicy policy, RateLimiter limiter,
                       AuditService audit) {
        this.users = users;
        this.encoder = encoder;
        this.policy = policy;
        this.limiter = limiter;
        this.audit = audit;
        this.dummyHash = encoder.encode("dummy-password-for-timing-equalisation");
    }

    public User register(String email, String password, String displayName, String clientIp) {
        enforce(limiter.hit("auth:register:ip:" + clientIp, REGISTER_PER_IP, REGISTER_WINDOW),
                "Too many registrations from this address");
        String normalisedEmail = email.strip();
        String name = displayName.strip();
        policy.check(password, normalisedEmail);
        User user = users.create(normalisedEmail, encoder.encode(password), name)
                .orElseThrow(() -> ApiException.conflict(AuthErrorCodes.EMAIL_TAKEN, "This email is already registered"));
        audit.record(new AuditEvent(ActorType.USER, user.id().toString(), null, "auth.register", "user",
                user.id().toString(), Outcome.ALLOWED, Map.of("ip", clientIp), null));
        return user;
    }

    public AuthenticatedUser login(String email, String password, String clientIp) {
        String normalisedEmail = email.strip();
        String accountKey = "auth:login:fail:" + sha256(normalisedEmail.toLowerCase(Locale.ROOT));
        enforce(limiter.hit("auth:login:ip:" + clientIp, LOGIN_PER_IP, LOGIN_WINDOW),
                "Too many login attempts from this address");
        enforce(limiter.peek(accountKey, FAILURES_PER_ACCOUNT), "Too many failed logins for this account");

        Optional<User> found = users.findByEmail(normalisedEmail);
        boolean passwordOk = encoder.matches(password, found.map(User::passwordHash).orElse(dummyHash));
        if (found.isEmpty() || !passwordOk || !found.get().active()) {
            limiter.hit(accountKey, FAILURES_PER_ACCOUNT, LOGIN_WINDOW);
            String reason = found.isEmpty() ? "unknown_email" : !passwordOk ? "bad_password" : "account_not_active";
            audit.record(new AuditEvent(ActorType.SYSTEM, "anonymous", null, "auth.login", "user",
                    found.map(u -> u.id().toString()).orElse("unknown"), Outcome.DENIED,
                    Map.of("reason", reason, "ip", clientIp), null));
            // One message for every cause, so the response does not reveal which accounts exist.
            throw new ApiException(401, AuthErrorCodes.BAD_CREDENTIALS, "Email or password is incorrect");
        }

        User user = found.get();
        limiter.reset(accountKey);
        if (encoder.upgradeEncoding(user.passwordHash())) {
            users.replacePasswordHash(user.id(), encoder.encode(password));
        }
        audit.record(new AuditEvent(ActorType.USER, user.id().toString(), null, "auth.login", "user",
                user.id().toString(), Outcome.ALLOWED, Map.of("ip", clientIp), null));
        return toPrincipal(user);
    }

    public void recordLogout(AuthenticatedUser user) {
        audit.record(new AuditEvent(ActorType.USER, user.id().toString(), null, "auth.logout", "user",
                user.id().toString(), Outcome.ALLOWED, Map.of(), null));
    }

    public static AuthenticatedUser toPrincipal(User user) {
        return new AuthenticatedUser(user.id(), user.email(), user.displayName(), user.platformRole().name());
    }

    private static void enforce(RateLimiter.Decision decision, String message) {
        if (!decision.allowed()) {
            throw new RateLimitedException(message, decision.retryAfterSeconds());
        }
    }

    private static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
