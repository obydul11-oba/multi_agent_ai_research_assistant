package ai.researchworkspace.auth.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import ai.researchworkspace.user.service.UserService;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.io.IOException;
import java.time.Clock;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Ends a session that must no longer be honoured, before authorisation runs:
 * the account was disabled or deleted (ADR-012 "account disabling must take effect immediately"),
 * the session is older than the 7-day absolute timeout (Ch.25.1), or the password was reset after it began. The request then continues
 * unauthenticated and protected routes answer 401.
 *
 * <p>Not a Spring bean on purpose: it is added to the security chain only, never to the servlet chain.
 */
public class ActiveSessionFilter extends OncePerRequestFilter {
    private final UserService users;
    private final SessionManager sessions;
    private final Clock clock;

    public ActiveSessionFilter(UserService users, SessionManager sessions, Clock clock) {
        this.users = users;
        this.sessions = sessions;
        this.clock = clock;
    }

    static String userHash(java.util.UUID id) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256")
                    .digest(id.toString().getBytes(java.nio.charset.StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d, 0, 8);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthenticatedUser user) {
            HttpSession session = request.getSession(false);
            boolean expired = session == null || SessionManager.expired(session, clock.instant());
            Object at = session == null ? null : session.getAttribute(SessionManager.LOGIN_AT);
            if (expired || !users.sessionAllowed(user.id(), at instanceof java.time.Instant i ? i : null)) {
                sessions.destroy(request);
            } else {
                // Ch.26.1: logs carry a hash of the user id, never the id or email.
                org.slf4j.MDC.put("userHash", userHash(user.id()));
            }
        }
        chain.doFilter(request, response);
    }
}
