package ai.researchworkspace.testsupport;

import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Stand-in for the Python runtime's internal API in integration tests ({@code rw.runtime.base-url} points here).
 * Answers 503 unless a test scripted a reply with {@link #reply}, so the Core takes its rules fallback by default.
 * Records the last request's Authorization header and body.
 */
public final class FakeRuntime {
    public record Seen(String path, String authorization, String body) {}

    private static final Deque<int[]> STATUSES = new ArrayDeque<>();
    private static final Deque<String> BODIES = new ArrayDeque<>();
    private static final AtomicReference<Seen> LAST = new AtomicReference<>();
    private static final HttpServer SERVER = start();

    private FakeRuntime() {}

    public static String url() {
        return "http://127.0.0.1:" + SERVER.getAddress().getPort();
    }

    /** The next call answers {@code status} with {@code json}. */
    public static synchronized void reply(int status, String json) {
        STATUSES.add(new int[] {status});
        BODIES.add(json);
    }

    public static synchronized void reset() {
        STATUSES.clear();
        BODIES.clear();
        LAST.set(null);
    }

    public static Seen last() {
        return LAST.get();
    }

    private static HttpServer start() {
        try {
            HttpServer s = HttpServer.create(new InetSocketAddress(InetAddress.getLoopbackAddress(), 0), 0);
            s.createContext("/", exchange -> {
                String body = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                LAST.set(new Seen(exchange.getRequestURI().getPath(),
                        exchange.getRequestHeaders().getFirst("Authorization"), body));
                int status;
                String json;
                synchronized (FakeRuntime.class) {
                    int[] st = STATUSES.poll();
                    status = st == null ? 503 : st[0];
                    json = st == null ? "{\"code\":\"INTENT_UNAVAILABLE\"}" : BODIES.poll();
                }
                byte[] out = json.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, out.length);
                exchange.getResponseBody().write(out);
                exchange.close();
            });
            s.start();
            return s;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
