package ai.researchworkspace.auth.service;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.AuditEvent;
import ai.researchworkspace.common.domain.RateLimitedException;
import ai.researchworkspace.common.service.AuditService;
import ai.researchworkspace.testsupport.InMemoryRateLimiter;
import ai.researchworkspace.user.domain.User;
import ai.researchworkspace.user.domain.User.PlatformRole;
import ai.researchworkspace.user.domain.User.UserStatus;
import ai.researchworkspace.user.service.UserService;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.security.crypto.password.PasswordEncoder;

class AuthServiceTest {
    static final PasswordEncoder ENCODER = new PasswordConfig().passwordEncoder();
    static final PasswordPolicy POLICY = new PasswordPolicy();
    static final AuthLimits LIMITS = AuthLimits.defaults();
    static final String PASSWORD = "correct horse battery staple";
    static final String HASH = ENCODER.encode(PASSWORD);

    UserService users;
    AuditService audit;
    InMemoryRateLimiter limiter;
    AuthService service;

    @BeforeEach
    void setUp() {
        users = mock(UserService.class);
        audit = mock(AuditService.class);
        limiter = new InMemoryRateLimiter();
        service = new AuthService(users, ENCODER, POLICY, limiter, audit, LIMITS);
    }

    static User user(UserStatus status) {
        return new User(UUID.randomUUID(), "r@example.org", HASH, "Rima", PlatformRole.USER, status, Map.of(),
                Instant.now(), Instant.now(), Instant.now());
    }

    @Test
    void registerHashesWithArgon2idAndAudits() {
        User created = user(UserStatus.ACTIVE);
        when(users.create(eq("r@example.org"), anyString(), eq("Rima"))).thenReturn(Optional.of(created));

        User result = service.register(" r@example.org ", PASSWORD, " Rima ", "10.0.0.1");

        ArgumentCaptor<String> hash = ArgumentCaptor.forClass(String.class);
        verify(users).create(eq("r@example.org"), hash.capture(), eq("Rima"));
        assertThat(hash.getValue()).startsWith("$argon2id$v=19$m=19456,t=2,p=1$");
        assertThat(ENCODER.matches(PASSWORD, hash.getValue())).isTrue();
        assertThat(result).isSameAs(created);
        verify(audit).record(any(AuditEvent.class));
    }

    @Test
    void loginBeforeVerificationIs403WhenRequired() {
        AccountEmailProperties required = new AccountEmailProperties(true, null, null, null, null, null, null);
        AuthService strict = new AuthService(users, ENCODER, POLICY, limiter, audit, LIMITS, required);
        User unverified = new User(UUID.randomUUID(), "r@example.org", HASH, "Rima", PlatformRole.USER,
                UserStatus.ACTIVE, Map.of(), Instant.now(), Instant.now(), null);
        when(users.findByEmail("r@example.org")).thenReturn(Optional.of(unverified));
        assertThatThrownBy(() -> strict.login("r@example.org", PASSWORD, "ip"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(403);
                    assertThat(e.code()).isEqualTo("EMAIL_NOT_VERIFIED");
                });
        // Not required (development default): the same account signs in.
        assertThat(service.login("r@example.org", PASSWORD, "ip").id()).isEqualTo(unverified.id());
    }

    @Test
    void registerWithTakenEmailIs409() {
        when(users.create(anyString(), anyString(), anyString())).thenReturn(Optional.empty());
        assertThatThrownBy(() -> service.register("r@example.org", PASSWORD, "Rima", "ip"))
                .isInstanceOfSatisfying(ApiException.class, e -> {
                    assertThat(e.status()).isEqualTo(409);
                    assertThat(e.code()).isEqualTo("EMAIL_TAKEN");
                });
    }

    @Test
    void registerRejectsWeakPasswordBeforeTouchingTheDatabase() {
        assertThatThrownBy(() -> service.register("r@example.org", "qwertyuiop123", "Rima", "ip"))
                .isInstanceOf(ApiException.class);
        verify(users, never()).create(anyString(), anyString(), anyString());
    }

    @Test
    void registrationIsRateLimitedPerIp() {
        when(users.create(anyString(), anyString(), anyString())).thenReturn(Optional.empty());
        for (int i = 0; i < LIMITS.registerPerIp(); i++) {
            assertThatThrownBy(() -> service.register("r@example.org", PASSWORD, "Rima", "1.2.3.4"))
                    .isInstanceOf(ApiException.class).isNotInstanceOf(RateLimitedException.class);
        }
        assertThatThrownBy(() -> service.register("r@example.org", PASSWORD, "Rima", "1.2.3.4"))
                .isInstanceOfSatisfying(RateLimitedException.class, e -> {
                    assertThat(e.status()).isEqualTo(429);
                    assertThat(e.retryAfterSeconds()).isPositive();
                });
    }

    @Test
    void loginReturnsPrincipalWithoutCredentials() {
        User u = user(UserStatus.ACTIVE);
        when(users.findByEmail("r@example.org")).thenReturn(Optional.of(u));
        AuthenticatedUser p = service.login("r@example.org", PASSWORD, "ip");
        assertThat(p).isEqualTo(new AuthenticatedUser(u.id(), u.email(), "Rima", "USER"));
    }

    @Test
    void wrongPasswordUnknownEmailAndDisabledAccountAllGiveTheSame401() {
        when(users.findByEmail("r@example.org")).thenReturn(Optional.of(user(UserStatus.ACTIVE)));
        when(users.findByEmail("d@example.org")).thenReturn(Optional.of(user(UserStatus.DISABLED)));
        when(users.findByEmail("nobody@example.org")).thenReturn(Optional.empty());
        for (String[] attempt : new String[][] {
                {"r@example.org", "wrong password value"}, {"nobody@example.org", PASSWORD}, {"d@example.org", PASSWORD}}) {
            assertThatThrownBy(() -> service.login(attempt[0], attempt[1], "ip"))
                    .isInstanceOfSatisfying(ApiException.class, e -> {
                        assertThat(e.status()).isEqualTo(401);
                        assertThat(e.code()).isEqualTo("BAD_CREDENTIALS");
                        assertThat(e.getMessage()).isEqualTo("Email or password is incorrect");
                    });
        }
    }

    @Test
    void fiveFailuresLockTheAccountEvenForTheRightPassword() {
        when(users.findByEmail("r@example.org")).thenReturn(Optional.of(user(UserStatus.ACTIVE)));
        for (int i = 0; i < LIMITS.failuresPerAccount(); i++) {
            String ip = "ip-" + i; // different addresses: the account limit applies across IPs
            assertThatThrownBy(() -> service.login("r@example.org", "wrong password value", ip))
                    .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(401));
        }
        assertThatThrownBy(() -> service.login("R@Example.org", PASSWORD, "another-ip"))
                .isInstanceOf(RateLimitedException.class);
    }

    @Test
    void successResetsTheFailureCounter() {
        when(users.findByEmail("r@example.org")).thenReturn(Optional.of(user(UserStatus.ACTIVE)));
        for (int i = 0; i < LIMITS.failuresPerAccount() - 1; i++) {
            assertThatThrownBy(() -> service.login("r@example.org", "wrong password value", "ip"))
                    .isInstanceOf(ApiException.class);
        }
        service.login("r@example.org", PASSWORD, "ip");
        assertThat(limiter.count("auth:login:fail:")).isZero();
    }

    @Test
    void loginIsRateLimitedPerIp() {
        when(users.findByEmail(anyString())).thenReturn(Optional.empty());
        for (int i = 0; i < LIMITS.loginPerIp(); i++) {
            String email = "user" + i + "@example.org";
            assertThatThrownBy(() -> service.login(email, PASSWORD, "9.9.9.9"))
                    .isInstanceOfSatisfying(ApiException.class, e -> assertThat(e.status()).isEqualTo(401));
        }
        assertThatThrownBy(() -> service.login("x@example.org", PASSWORD, "9.9.9.9"))
                .isInstanceOf(RateLimitedException.class);
    }
}
