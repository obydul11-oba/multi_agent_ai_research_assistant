package ai.researchworkspace.common.domain;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * The Core API's own ES256 key pair in PEM (prefix {@code rw.core}). It signs execution grant tokens (Ch.19.6) and,
 * from U08, the service tokens the Core sends to the runtime. Blank means "generate a throw-away pair at start",
 * which only suits a single local instance.
 */
@ConfigurationProperties("rw.core")
public record CoreKeyProperties(String privateKey, String publicKey) {}
