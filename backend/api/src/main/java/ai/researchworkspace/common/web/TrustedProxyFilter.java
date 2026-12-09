package ai.researchworkspace.common.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletRequestWrapper;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.regex.Pattern;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * Client address from a trusted web front end on another network (D102): when the web app is hosted on a platform
 * such as Vercel, every API request arrives from the platform's addresses, so per-IP limits (Ch.25.1) would see one
 * client. The web app's proxy sends the visitor's address in {@value #CLIENT_IP_HEADER} together with a shared
 * secret in {@value #SECRET_HEADER}; only when the secret matches does that address become the request's remote
 * address. Without a configured secret ({@code RW_PROXY_SHARED_SECRET}) the headers are ignored.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE + 1)
public class TrustedProxyFilter extends OncePerRequestFilter {
    public static final String SECRET_HEADER = "X-RW-Proxy-Secret";
    public static final String CLIENT_IP_HEADER = "X-RW-Client-IP";
    /** An IPv4 or IPv6 literal; never a host name (no DNS lookups, nothing else smuggled into rate-limit keys). */
    private static final Pattern IP_LITERAL = Pattern.compile("^(?:\\d{1,3}(?:\\.\\d{1,3}){3}|[0-9A-Fa-f:.]{2,45})$");

    private final byte[] secret;

    public TrustedProxyFilter(@Value("${rw.proxy.shared-secret:}") String secret) {
        this.secret = secret == null || secret.isBlank() ? null : secret.trim().getBytes(StandardCharsets.UTF_8);
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String clientIp = trustedClientIp(request);
        chain.doFilter(clientIp == null ? request : new ClientAddress(request, clientIp), response);
    }

    String trustedClientIp(HttpServletRequest request) {
        if (secret == null) {
            return null;
        }
        String given = request.getHeader(SECRET_HEADER);
        if (given == null || !MessageDigest.isEqual(secret, given.trim().getBytes(StandardCharsets.UTF_8))) {
            return null;
        }
        String header = request.getHeader(CLIENT_IP_HEADER);
        if (header == null) {
            return null;
        }
        String ip = header.trim();
        boolean literal = IP_LITERAL.matcher(ip).matches() && (ip.contains(".") || ip.contains(":"));
        return literal ? ip : null;
    }

    private static final class ClientAddress extends HttpServletRequestWrapper {
        private final String address;

        ClientAddress(HttpServletRequest request, String address) {
            super(request);
            this.address = address;
        }

        @Override
        public String getRemoteAddr() {
            return address;
        }

        @Override
        public String getRemoteHost() {
            return address;
        }
    }
}
