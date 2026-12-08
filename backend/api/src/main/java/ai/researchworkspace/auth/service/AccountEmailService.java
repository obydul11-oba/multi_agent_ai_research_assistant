package ai.researchworkspace.auth.service;

import ai.researchworkspace.auth.domain.AuthErrorCodes;
import ai.researchworkspace.auth.repository.AuthTokenRepository;
import ai.researchworkspace.auth.repository.AuthTokenRepository.Purpose;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.AuditEvent.ActorType;
import ai.researchworkspace.common.domain.AuditEvent.Outcome;
import ai.researchworkspace.common.domain.RateLimitedException;
import ai.researchworkspace.common.domain.RateLimiter;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.common.service.Mailer;
import ai.researchworkspace.user.domain.User;
import ai.researchworkspace.user.repository.UserRepository;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.security.SecureRandom;
import java.time.Clock;
import java.util.Base64;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * Email verification and password reset (Ch.25.1 "email verification; password reset with single-use tokens").
 *
 * <ul>
 *   <li>Tokens: 256 random bits, sent only in the email link, stored as SHA-256; single use; verification 24 h,
 *       reset 30 min (defaults); a new link voids the earlier unused ones.</li>
 *   <li>Requests for a link answer the same whether or not the account exists (no account discovery) and are
 *       limited per IP and per address.</li>
 *   <li>A reset sets the new password (policy checked before the token is used), confirms the address (the link
 *       proved access to the mailbox) and ends every session of the account.</li>
 * </ul>
 */
@Service
public class AccountEmailService {
    private static final Logger log = LoggerFactory.getLogger(AccountEmailService.class);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final UserRepository users;
    private final AuthTokenRepository tokens;
    private final Mailer mailer;
    private final PasswordEncoder encoder;
    private final PasswordPolicy policy;
    private final RateLimiter limiter;
    private final AuditService audit;
    private final AccountEmailProperties props;
    private final Clock clock;

    public AccountEmailService(UserRepository users, AuthTokenRepository tokens, Mailer mailer,
                               PasswordEncoder encoder, PasswordPolicy policy, RateLimiter limiter,
                               AuditService audit, AccountEmailProperties props, Clock clock) {
        this.users = users;
        this.tokens = tokens;
        this.mailer = mailer;
        this.encoder = encoder;
        this.policy = policy;
        this.limiter = limiter;
        this.audit = audit;
        this.props = props;
        this.clock = clock;
    }

    public boolean verificationRequired() {
        return props.requireVerification();
    }

    /** After registration: emails the confirmation link. A mail failure is logged; the user can ask again. */
    public boolean sendVerification(User user) {
        if (user.emailVerified()) {
            return false;
        }
        String token = issue(user.id(), Purpose.VERIFY_EMAIL);
        String link = props.webBaseUrl() + "/verify-email?token=" + token;
        return deliver(user.email(), "Confirm your email address", """
                Hello %s,

                Confirm the email address of your Research Workspace account by opening this link:

                %s

                The link works once and expires in %d hours. If you did not create an account, ignore this email.
                """.formatted(user.displayName(), link, props.verifyTtl().toHours()));
    }

    /** POST /auth/verify-email/resend: same answer whether or not the address has an unverified account. */
    public void resendVerification(String email, String clientIp) {
        String address = email.strip();
        limit(address, clientIp);
        users.findByEmail(address).filter(User::active).filter(u -> !u.emailVerified()).ifPresent(this::sendVerification);
    }

    /** POST /auth/verify-email: confirms the address. 400 TOKEN_INVALID for an unknown, used or expired link. */
    @Transactional
    public void verify(String token, String clientIp) {
        enforce(limiter.hit("auth:token:ip:" + clientIp, props.requestsPerIp(), props.requestWindow()));
        UUID userId = tokens.consume(Purpose.VERIFY_EMAIL, hash(token)).orElseThrow(AccountEmailService::invalid);
        users.markEmailVerified(userId);
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), null, "auth.email_verified", "user",
                userId.toString(), Outcome.ALLOWED, Map.of("ip", clientIp), null));
    }

    /** POST /auth/password-reset: emails a reset link if the address has an active account; same answer either way. */
    public void requestReset(String email, String clientIp) {
        String address = email.strip();
        limit(address, clientIp);
        Optional<User> user = users.findByEmail(address).filter(User::active);
        user.ifPresent(u -> {
            String token = issue(u.id(), Purpose.RESET_PASSWORD);
            String link = props.webBaseUrl() + "/reset-password?token=" + token;
            deliver(u.email(), "Reset your password", """
                    Hello %s,

                    Someone asked to reset the password of your Research Workspace account. To choose a new
                    password, open this link:

                    %s

                    The link works once and expires in %d minutes. If you did not ask for this, ignore this email;
                    your password stays the same.
                    """.formatted(u.displayName(), link, props.resetTtl().toMinutes()));
        });
        audit.record(new AuditEvent(ActorType.SYSTEM, "anonymous", null, "auth.password_reset_requested", "user",
                user.map(u -> u.id().toString()).orElse("unknown"), user.isPresent() ? Outcome.ALLOWED : Outcome.DENIED,
                Map.of("ip", clientIp), null));
    }

    /** POST /auth/password-reset/confirm: sets the new password and ends every session of the account. */
    @Transactional
    public void resetPassword(String token, String newPassword, String clientIp) {
        enforce(limiter.hit("auth:token:ip:" + clientIp, props.requestsPerIp(), props.requestWindow()));
        String h = hash(token);
        UUID userId = tokens.findValid(Purpose.RESET_PASSWORD, h).orElseThrow(AccountEmailService::invalid);
        User user = users.findById(userId).filter(User::active).orElseThrow(AccountEmailService::invalid);
        policy.check(newPassword, user.email());   // before the token is used, so a weak password can be corrected
        tokens.consume(Purpose.RESET_PASSWORD, h).orElseThrow(AccountEmailService::invalid);
        tokens.voidAll(userId, Purpose.RESET_PASSWORD);
        users.resetPassword(userId, encoder.encode(newPassword));
        users.markEmailVerified(userId);
        limiter.reset("auth:login:fail:" + sha256(user.email().toLowerCase(Locale.ROOT)));
        audit.record(new AuditEvent(ActorType.USER, userId.toString(), null, "auth.password_reset", "user",
                userId.toString(), Outcome.ALLOWED, Map.of("ip", clientIp), null));
    }

    /** Daily retention pass: tokens expired more than a day ago. */
    @Transactional
    public int deleteExpiredTokens() {
        return tokens.deleteExpired(clock.instant().minus(java.time.Duration.ofDays(1)));
    }

    private String issue(UUID userId, Purpose purpose) {
        byte[] bytes = new byte[32];
        RANDOM.nextBytes(bytes);
        String token = Base64.getUrlEncoder().withoutPadding().encodeToString(bytes);
        var ttl = purpose == Purpose.VERIFY_EMAIL ? props.verifyTtl() : props.resetTtl();
        tokens.issue(userId, purpose, hash(token), clock.instant().plus(ttl));
        return token;
    }

    private boolean deliver(String to, String subject, String body) {
        try {
            mailer.send(to, subject, body);
            return true;
        } catch (RuntimeException e) {
            log.warn("account email '{}' could not be sent: {}", subject, e.toString());
            return false;
        }
    }

    private void limit(String email, String clientIp) {
        enforce(limiter.hit("auth:email:ip:" + clientIp, props.requestsPerIp(), props.requestWindow()));
        enforce(limiter.hit("auth:email:account:" + sha256(email.toLowerCase(Locale.ROOT)),
                props.requestsPerAccount(), props.requestWindow()));
    }

    private static void enforce(RateLimiter.Decision d) {
        if (!d.allowed()) {
            throw new RateLimitedException("Too many requests; try again later", d.retryAfterSeconds());
        }
    }

    private static ApiException invalid() {
        return new ApiException(400, AuthErrorCodes.TOKEN_INVALID,
                "This link is invalid, already used or expired; ask for a new one");
    }

    static String hash(String token) {
        return sha256(token == null ? "" : token);
    }

    static String sha256(String value) {
        try {
            return HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8)));
        } catch (NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }
}
