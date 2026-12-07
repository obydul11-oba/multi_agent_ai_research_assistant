package ai.researchworkspace.auth.service;

import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Auth rate limits (Ch.25.1 "per IP on auth"; Ch.20.3 "429 after repeated failures"), property prefix
 * {@code rw.auth.limits}. Unset values take the defaults below.
 */
@ConfigurationProperties("rw.auth.limits")
public record AuthLimits(
        Integer registerPerIp,
        Duration registerWindow,
        Integer loginPerIp,
        Integer failuresPerAccount,
        Duration loginWindow) {

    public AuthLimits {
        registerPerIp = registerPerIp == null ? 10 : registerPerIp;
        registerWindow = registerWindow == null ? Duration.ofHours(1) : registerWindow;
        loginPerIp = loginPerIp == null ? 30 : loginPerIp;
        failuresPerAccount = failuresPerAccount == null ? 5 : failuresPerAccount;
        loginWindow = loginWindow == null ? Duration.ofMinutes(15) : loginWindow;
    }

    public static AuthLimits defaults() {
        return new AuthLimits(null, null, null, null, null);
    }
}
