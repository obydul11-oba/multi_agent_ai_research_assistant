package ai.researchworkspace.auth.web;

import java.time.Duration;
import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Service identities allowed to call {@code /internal/**} (blueprint Ch.19.6), prefix {@code rw.internal.auth}.
 *
 * @param issuers     issuer name (the JWT {@code iss}) to its ES256 public key in PEM (SubjectPublicKeyInfo)
 * @param audience    required {@code aud}
 * @param maxLifetime longest accepted {@code exp - iat}
 * @param clockSkew   tolerance for {@code exp} and {@code iat}
 */
@ConfigurationProperties("rw.internal.auth")
public record InternalAuthProperties(
        Map<String, String> issuers, String audience, Duration maxLifetime, Duration clockSkew) {

    public InternalAuthProperties {
        issuers = issuers == null ? Map.of() : Map.copyOf(issuers);
        audience = audience == null ? "core-internal" : audience;
        maxLifetime = maxLifetime == null ? Duration.ofMinutes(5) : maxLifetime;
        clockSkew = clockSkew == null ? Duration.ofSeconds(30) : clockSkew;
    }
}
