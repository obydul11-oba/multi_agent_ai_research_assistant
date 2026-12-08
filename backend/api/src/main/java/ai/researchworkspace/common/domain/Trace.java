package ai.researchworkspace.common.domain;

import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.regex.Pattern;
import org.slf4j.MDC;

/**
 * W3C trace context for logs and commands (Ch.19.8 "one W3C trace context starts at the browser request, is stored
 * in the outbox payload, and is continued by the worker"; Ch.26.1 structured logs with traceId). The current context
 * lives in the logging MDC ({@code traceId}, {@code traceparent}) for the request's thread.
 */
public final class Trace {
    public static final String TRACE_ID = "traceId";
    public static final String TRACEPARENT = "traceparent";
    private static final Pattern W3C = Pattern.compile("00-([0-9a-f]{32})-([0-9a-f]{16})-([0-9a-f]{2})");
    private static final SecureRandom RANDOM = new SecureRandom();

    /** Continues a valid incoming {@code traceparent} with a new span, or starts a new trace. */
    public static String continueOrStart(String incoming) {
        String traceId = null;
        if (incoming != null) {
            var m = W3C.matcher(incoming.strip());
            if (m.matches() && !m.group(1).equals("0".repeat(32))) {
                traceId = m.group(1);
            }
        }
        if (traceId == null) {
            traceId = hex(16);
        }
        return "00-" + traceId + "-" + hex(8) + "-01";
    }

    public static String traceIdOf(String traceparent) {
        return traceparent.substring(3, 35);
    }

    /** Sets the context for this thread; {@link #clear()} afterwards. */
    public static void set(String traceparent) {
        MDC.put(TRACEPARENT, traceparent);
        MDC.put(TRACE_ID, traceIdOf(traceparent));
    }

    public static void clear() {
        MDC.remove(TRACEPARENT);
        MDC.remove(TRACE_ID);
    }

    /** The current traceparent, or null outside a request. */
    public static String current() {
        return MDC.get(TRACEPARENT);
    }

    public static String currentTraceId() {
        return MDC.get(TRACE_ID);
    }

    private static String hex(int bytes) {
        byte[] b = new byte[bytes];
        RANDOM.nextBytes(b);
        return HexFormat.of().formatHex(b);
    }

    private Trace() {}
}
