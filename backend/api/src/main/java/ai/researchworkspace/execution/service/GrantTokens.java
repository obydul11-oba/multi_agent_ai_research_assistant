package ai.researchworkspace.execution.service;

import ai.researchworkspace.common.domain.ApiException;
import ai.researchworkspace.common.domain.CoreKeyProperties;
import ai.researchworkspace.execution.domain.ExecutionErrorCodes;
import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.ECDSASigner;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyFactory;
import java.security.KeyPairGenerator;
import java.security.interfaces.ECPrivateKey;
import java.security.interfaces.ECPublicKey;
import java.security.spec.ECGenParameterSpec;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.Date;
import java.util.HashMap;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * Per-attempt grant tokens (blueprint Ch.19.6): issued at claim, carrying execution id, attempt number, project id,
 * granted tools and expiry, and required on every attempt-scoped callback. The Core takes the project from the
 * token, never from the request body. Signed ES256 with the Core's key; audience {@code core-grant}.
 */
@Component
public class GrantTokens {
    public static final String ISSUER = "core-api";
    public static final String AUDIENCE = "core-grant";
    private static final Logger log = LoggerFactory.getLogger(GrantTokens.class);

    /** The verified content of a grant. */
    public record Grant(UUID executionId, int attemptNo, UUID projectId, Map<String, Integer> tools,
                        Instant expiresAt) {}

    private final ECDSASigner signer;
    private final ECDSAVerifier verifier;
    private final Clock clock;

    public GrantTokens(CoreKeyProperties keys, Clock clock) {
        this.clock = clock;
        try {
            ECPrivateKey priv;
            ECPublicKey pub;
            if (blank(keys.privateKey()) || blank(keys.publicKey())) {
                log.warn("rw.core.private-key/public-key not set: using a throw-away key pair; grant tokens will not "
                        + "survive a restart or work across instances (run scripts/gen-dev-keys.sh)");
                KeyPairGenerator g = KeyPairGenerator.getInstance("EC");
                g.initialize(new ECGenParameterSpec("secp256r1"));
                var pair = g.generateKeyPair();
                priv = (ECPrivateKey) pair.getPrivate();
                pub = (ECPublicKey) pair.getPublic();
            } else {
                KeyFactory f = KeyFactory.getInstance("EC");
                priv = (ECPrivateKey) f.generatePrivate(new PKCS8EncodedKeySpec(der(keys.privateKey())));
                pub = (ECPublicKey) f.generatePublic(new X509EncodedKeySpec(der(keys.publicKey())));
            }
            this.signer = new ECDSASigner(priv);
            this.verifier = new ECDSAVerifier(pub);
        } catch (Exception e) {
            throw new IllegalStateException("invalid rw.core key pair", e);
        }
    }

    public String issue(UUID executionId, int attemptNo, UUID projectId, Map<String, Integer> tools,
                        Instant expiresAt) {
        Instant now = clock.instant();
        JWTClaimsSet claims = new JWTClaimsSet.Builder()
                .issuer(ISSUER).audience(AUDIENCE).subject(executionId.toString())
                .issueTime(Date.from(now)).expirationTime(Date.from(expiresAt))
                .claim("executionId", executionId.toString()).claim("attemptNo", attemptNo)
                .claim("projectId", projectId.toString()).claim("tools", new HashMap<>(tools))
                .build();
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256), claims);
            jwt.sign(signer);
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Verifies the token and that it was issued for this execution and attempt; 403 GRANT_INVALID otherwise. */
    public Grant verify(String token, UUID executionId, int attemptNo) {
        Grant g = verifyExecution(token, executionId);
        if (g.attemptNo() != attemptNo) {
            throw invalid("grant was issued for another execution or attempt");
        }
        return g;
    }

    /** For execution-scoped calls without an attempt in the path (knowledge search): the attempt comes from the grant. */
    public Grant verifyExecution(String token, UUID executionId) {
        if (token == null || token.isBlank()) {
            throw invalid("an execution grant is required");
        }
        try {
            SignedJWT jwt = SignedJWT.parse(token.strip());
            if (!JWSAlgorithm.ES256.equals(jwt.getHeader().getAlgorithm()) || !jwt.verify(verifier)) {
                throw invalid("grant signature is invalid");
            }
            JWTClaimsSet c = jwt.getJWTClaimsSet();
            if (!ISSUER.equals(c.getIssuer()) || c.getAudience() == null || !c.getAudience().contains(AUDIENCE)) {
                throw invalid("grant issuer or audience is wrong");
            }
            if (c.getExpirationTime() == null || c.getExpirationTime().toInstant().isBefore(clock.instant())) {
                throw invalid("grant has expired");
            }
            Grant g = new Grant(UUID.fromString(c.getStringClaim("executionId")),
                    c.getIntegerClaim("attemptNo"), UUID.fromString(c.getStringClaim("projectId")),
                    tools(c.getJSONObjectClaim("tools")), c.getExpirationTime().toInstant());
            if (!g.executionId().equals(executionId)) {
                throw invalid("grant was issued for another execution or attempt");
            }
            return g;
        } catch (ParseException | JOSEException | RuntimeException e) {
            if (e instanceof ApiException api) {
                throw api;
            }
            throw invalid("grant is malformed");
        }
    }

    private static Map<String, Integer> tools(Map<String, Object> raw) {
        Map<String, Integer> out = new HashMap<>();
        if (raw != null) {
            raw.forEach((k, v) -> out.put(k, v instanceof Number n ? n.intValue() : 0));
        }
        return out;
    }

    private static ApiException invalid(String message) {
        return new ApiException(403, ExecutionErrorCodes.GRANT_INVALID, message);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static byte[] der(String pem) {
        return Base64.getDecoder().decode(pem.replaceAll("-----(BEGIN|END) [A-Z ]+-----", "").replaceAll("\\s", ""));
    }
}
