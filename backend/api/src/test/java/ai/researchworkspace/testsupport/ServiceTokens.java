package ai.researchworkspace.testsupport;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.MACSigner;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.nio.charset.StandardCharsets;
import java.security.KeyFactory;
import java.security.interfaces.ECPrivateKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.time.Duration;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.UUID;
import org.springframework.core.io.ClassPathResource;

/** Mints service JWTs with the TEST-ONLY keys in src/test/resources/internal-auth. */
public final class ServiceTokens {
    public static final String AUDIENCE = "core-internal";

    /** A token as the publisher CLI makes it: ES256, 2 minutes, scope {@code catalog:publish}. */
    public static String ciPublisher() {
        return mint("ci-publisher", "ci-publisher", "catalog:publish", AUDIENCE, Instant.now(), Duration.ofMinutes(2));
    }

    /** A token as the Python runtime makes it: ES256, issuer {@code agent-runtime}, 2 minutes. */
    public static String agentRuntime() {
        return mint("agent-runtime", "agent-runtime", "", AUDIENCE, Instant.now(), Duration.ofMinutes(2));
    }

    public static String mint(String keyName, String issuer, String scope, String audience, Instant issuedAt,
                              Duration lifetime) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder()
                    .issuer(issuer).subject(issuer).audience(audience)
                    .issueTime(Date.from(issuedAt)).expirationTime(Date.from(issuedAt.plus(lifetime)))
                    .jwtID(UUID.randomUUID().toString()).claim("scope", scope).build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256), claims);
            jwt.sign(new ECDSASigner(privateKey(keyName)));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    /** An HS256 token, which the Core must refuse whatever its claims say. */
    public static String hs256(String issuer) {
        try {
            JWTClaimsSet claims = new JWTClaimsSet.Builder().issuer(issuer).subject(issuer).audience(AUDIENCE)
                    .issueTime(new Date()).expirationTime(Date.from(Instant.now().plusSeconds(60)))
                    .claim("scope", "catalog:publish").build();
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.HS256), claims);
            jwt.sign(new MACSigner("0123456789abcdef0123456789abcdef".getBytes(StandardCharsets.UTF_8)));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    public static String publicKeyPem(String keyName) {
        return read("internal-auth/" + keyName + ".pub.pem");
    }

    private static ECPrivateKey privateKey(String keyName) throws Exception {
        String body = read("internal-auth/" + keyName + ".key.pem")
                .replaceAll("-----(BEGIN|END) PRIVATE KEY-----", "").replaceAll("\\s", "");
        return (ECPrivateKey) KeyFactory.getInstance("EC")
                .generatePrivate(new PKCS8EncodedKeySpec(Base64.getDecoder().decode(body)));
    }

    private static String read(String path) {
        try {
            return new ClassPathResource(path).getContentAsString(StandardCharsets.UTF_8);
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    private ServiceTokens() {}
}
