package ai.researchworkspace.auth.service;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * {@code rw.auth.email.*} (Ch.25.1, Ch.27.1 step 1). {@code requireVerification}: sign-in refused until the address
 * is confirmed (on in the production profile; off by default for local development and tests).
 * {@code webBaseUrl}: origin written into emailed links.
 */
@ConfigurationProperties("rw.auth.email")
public record AccountEmailProperties(Boolean requireVerification, Duration verifyTtl, Duration resetTtl,
                                     String webBaseUrl, Integer requestsPerIp, Integer requestsPerAccount,
                                     Duration requestWindow) {
    public AccountEmailProperties {
        requireVerification = requireVerification != null && requireVerification;
        verifyTtl = verifyTtl == null ? Duration.ofHours(24) : verifyTtl;
        resetTtl = resetTtl == null ? Duration.ofMinutes(30) : resetTtl;
        webBaseUrl = webBaseUrl == null || webBaseUrl.isBlank() ? "http://localhost:3000"
                : webBaseUrl.replaceAll("/+$", "");
        requestsPerIp = requestsPerIp == null ? 20 : requestsPerIp;
        requestsPerAccount = requestsPerAccount == null ? 3 : requestsPerAccount;
        requestWindow = requestWindow == null ? Duration.ofHours(1) : requestWindow;
    }

    public static AccountEmailProperties defaults() {
        return new AccountEmailProperties(null, null, null, null, null, null, null);
    }
}
