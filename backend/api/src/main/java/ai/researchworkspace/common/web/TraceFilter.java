package ai.researchworkspace.common.web;

import ai.researchworkspace.common.domain.Trace;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

/**
 * First filter of every request: continues the caller's W3C {@code traceparent} (the runtime's calls carry one) or
 * starts a trace, puts it in the logging context, and returns the trace id as {@code X-Trace-Id} so a user can quote
 * it when reporting a problem (Ch.26.4 step 2 "follow traceId").
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class TraceFilter extends OncePerRequestFilter {
    public static final String RESPONSE_HEADER = "X-Trace-Id";

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String traceparent = Trace.continueOrStart(request.getHeader(Trace.TRACEPARENT));
        Trace.set(traceparent);
        response.setHeader(RESPONSE_HEADER, Trace.traceIdOf(traceparent));
        try {
            chain.doFilter(request, response);
        } finally {
            Trace.clear();
            org.slf4j.MDC.remove("userHash");
        }
    }
}
