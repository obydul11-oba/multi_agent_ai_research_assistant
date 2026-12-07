package ai.researchworkspace.auth.web;

import ai.researchworkspace.auth.domain.AuthenticatedUser;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.servlet.http.HttpSession;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.core.context.SecurityContextHolderStrategy;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.security.web.csrf.CsrfToken;
import org.springframework.security.web.csrf.CsrfTokenRepository;

/**
 * Establishes and destroys server-side sessions (ADR-012). The session itself lives in Redis via Spring Session;
 * the browser holds only the opaque {@code rw_session} cookie.
 */
public class SessionManager {
    /** Session attribute holding the login time, for the 7-day absolute timeout (Ch.25.1). */
    public static final String LOGIN_AT = "rw.loginAt";
    public static final Duration ABSOLUTE_TIMEOUT = Duration.ofDays(7);

    private final SecurityContextRepository contextRepository;
    private final CsrfTokenRepository csrfRepository;
    private final SecurityContextHolderStrategy holder = SecurityContextHolder.getContextHolderStrategy();

    public SessionManager(SecurityContextRepository contextRepository, CsrfTokenRepository csrfRepository) {
        this.contextRepository = contextRepository;
        this.csrfRepository = csrfRepository;
    }

    /** Logs the user in: rotates the session id (fixation defence), stores the principal, issues a new CSRF token. */
    public String establish(AuthenticatedUser user, HttpServletRequest request, HttpServletResponse response) {
        HttpSession existing = request.getSession(false);
        if (existing != null) {
            request.changeSessionId();
        }
        HttpSession session = request.getSession(true);
        session.setAttribute(LOGIN_AT, Instant.now());

        var authority = new SimpleGrantedAuthority("ROLE_" + user.platformRole());
        SecurityContext context = holder.createEmptyContext();
        context.setAuthentication(UsernamePasswordAuthenticationToken.authenticated(user, null, List.of(authority)));
        holder.setContext(context);
        contextRepository.saveContext(context, request, response);

        csrfRepository.saveToken(null, request, response);
        CsrfToken token = csrfRepository.generateToken(request);
        csrfRepository.saveToken(token, request, response);
        return token.getToken();
    }

    /** Current CSRF token for an authenticated session, creating one if the session has none. */
    public String csrfToken(HttpServletRequest request, HttpServletResponse response) {
        CsrfToken token = csrfRepository.loadToken(request);
        if (token == null) {
            token = csrfRepository.generateToken(request);
            csrfRepository.saveToken(token, request, response);
        }
        return token.getToken();
    }

    public void destroy(HttpServletRequest request) {
        holder.clearContext();
        HttpSession session = request.getSession(false);
        if (session != null) {
            session.invalidate();
        }
    }

    /** True if the session was established more than {@link #ABSOLUTE_TIMEOUT} ago (or never recorded a login). */
    public static boolean expired(HttpSession session, Instant now) {
        Object at = session.getAttribute(LOGIN_AT);
        return !(at instanceof Instant loginAt) || loginAt.plus(ABSOLUTE_TIMEOUT).isBefore(now);
    }
}
