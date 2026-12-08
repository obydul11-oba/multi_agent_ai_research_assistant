package ai.researchworkspace.agent.repository;

import ai.researchworkspace.agent.domain.Embeddings;
import ai.researchworkspace.agent.domain.IntentCall;
import ai.researchworkspace.agent.domain.RuntimeProperties;
import ai.researchworkspace.common.repository.CoreKeys;
import com.nimbusds.jwt.JWTClaimsSet;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Clock;
import java.time.Instant;
import java.util.Date;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.json.JsonMapper;

/**
 * Short synchronous calls to the Python runtime (blueprint Ch.19.4, Appendix D AgentRuntimeClient): intent analysis
 * now, embeddings from U10. Agent runs never come here; they go through the queue. Each call carries a fresh Core
 * service token (ES256, {@code iss=core-api}, {@code aud=agent-runtime}, 60 s). Built on the JDK HTTP client: the
 * data layer stays free of Spring's web stack.
 */
@Repository
public class AgentRuntimeClient {
    public static final String AUDIENCE = "agent-runtime";
    static final long TOKEN_LIFETIME_S = 60;
    private static final Logger log = LoggerFactory.getLogger(AgentRuntimeClient.class);

    private final RuntimeProperties props;
    private final CoreKeys keys;
    private final JsonMapper json;
    private final Clock clock;
    private final HttpClient http;

    public AgentRuntimeClient(RuntimeProperties props, CoreKeys keys, JsonMapper json, Clock clock) {
        this.props = props;
        this.keys = keys;
        this.json = json;
        this.clock = clock;
        this.http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1)
                .connectTimeout(props.connectTimeout()).build();
    }

    /** Empty means "use the rules fallback": recommendation must not fail because the model did (Ch.8.1). */
    public Optional<IntentCall.Response> analyzeIntent(IntentCall.Request request) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(props.baseUrl() + "/internal/v1/intent/analyze"))
                    .timeout(props.readTimeout())
                    .header("Authorization", "Bearer " + serviceToken())
                    .header("Content-Type", "application/json")
                    .header("traceparent", traceparent())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(request)))
                    .build();
            HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() != 200) {
                log.warn("intent analysis answered {}; using the rules fallback", res.statusCode());
                return Optional.empty();
            }
            return Optional.ofNullable(json.readValue(res.body(), IntentCall.Response.class));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {   // connect refused, timeout, unreadable body
            log.warn("intent analysis unavailable ({}); using the rules fallback", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    /**
     * Query vectors from the runtime's embedding model (Ch.19.4). Empty when the runtime is down, slow or answers
     * with an error: search then falls back to lexical ranking and says so (Ch.20.11, Ch.23.8).
     */
    public Optional<Embeddings> embed(List<String> texts) {
        try {
            HttpRequest req = HttpRequest.newBuilder(URI.create(props.baseUrl() + "/internal/v1/embeddings"))
                    .timeout(props.readTimeout())
                    .header("Authorization", "Bearer " + serviceToken())
                    .header("Content-Type", "application/json")
                    .header("traceparent", traceparent())
                    .POST(HttpRequest.BodyPublishers.ofByteArray(json.writeValueAsBytes(Map.of("texts", texts))))
                    .build();
            HttpResponse<byte[]> res = http.send(req, HttpResponse.BodyHandlers.ofByteArray());
            if (res.statusCode() != 200) {
                log.warn("embeddings answered {}; searching lexically", res.statusCode());
                return Optional.empty();
            }
            Embeddings e = json.readValue(res.body(), Embeddings.class);
            return e == null || e.vectors() == null || e.vectors().size() != texts.size() ? Optional.empty()
                    : Optional.of(e);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            return Optional.empty();
        } catch (Exception e) {
            log.warn("embeddings unavailable ({}); searching lexically", e.getClass().getSimpleName());
            return Optional.empty();
        }
    }

    String serviceToken() {
        Instant now = clock.instant();
        return keys.sign(new JWTClaimsSet.Builder()
                .issuer(CoreKeys.ISSUER).subject(CoreKeys.ISSUER).audience(AUDIENCE)
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(TOKEN_LIFETIME_S)))
                .jwtID(UUID.randomUUID().toString())
                .build());
    }

    /** Ch.19.8: the runtime continues the caller's trace. */
    private static String traceparent() {
        String current = ai.researchworkspace.common.domain.Trace.current();
        return current != null ? current : ai.researchworkspace.common.domain.Trace.continueOrStart(null);
    }
}
