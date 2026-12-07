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
 * or the session is older than the 7-day absolute timeout (Ch.25.1). The request then continues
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

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth != null && auth.getPrincipal() instanceof AuthenticatedUser user) {
            HttpSession session = request.getSession(false);
            boolean expired = session == null || SessionManager.expired(session, clock.instant());
            if (expired || !users.isActive(user.id())) {
                sessions.destroy(request);
            }
        }
        chain.doFilter(request, response);
    }
}
