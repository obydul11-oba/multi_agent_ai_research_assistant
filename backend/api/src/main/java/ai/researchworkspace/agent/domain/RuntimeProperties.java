package ai.researchworkspace.agent.domain;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Where and how the Core calls the runtime's internal API (prefix {@code rw.runtime}, Ch.19.4). */
@ConfigurationProperties("rw.runtime")
public record RuntimeProperties(String baseUrl, Duration connectTimeout, Duration readTimeout) {
    public RuntimeProperties {
        baseUrl = baseUrl == null || baseUrl.isBlank() ? "http://localhost:8000" : baseUrl.replaceAll("/+$", "");
        connectTimeout = connectTimeout == null ? Duration.ofSeconds(2) : connectTimeout;
        readTimeout = readTimeout == null ? Duration.ofSeconds(8) : readTimeout;
    }
}
