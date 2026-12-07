package ai.researchworkspace.auth.web;

import com.nimbusds.jose.JOSEException;
import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.crypto.ECDSAVerifier;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.security.KeyFactory;
import java.security.interfaces.ECPublicKey;
import java.security.spec.X509EncodedKeySpec;
import java.text.ParseException;
import java.time.Clock;
import java.time.Instant;
import java.util.Base64;
import java.util.HashMap;
import java.util.Map;
import org.springframework.security.oauth2.jwt.BadJwtException;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtDecoder;

/**
 * Verifies service JWTs on the internal API (blueprint Ch.19.6): ES256 only, signed by the key registered for the
 * token's issuer, {@code aud} must contain the configured audience, and the token must be current and short-lived.
 * An issuer without a configured key is rejected, so with no issuers configured every internal call is refused.
 */
public class InternalJwtDecoder implements JwtDecoder {
    private final Map<String, ECDSAVerifier> verifiers = new HashMap<>();
    private final InternalAuthProperties props;
    private final Clock clock;

    public InternalJwtDecoder(InternalAuthProperties props, Clock clock) {
        this.props = props;
        this.clock = clock;
        props.issuers().forEach((issuer, pem) -> {
            if (pem != null && !pem.isBlank()) {  // a blank key means "this issuer is not allowed"
                verifiers.put(issuer, verifier(issuer, pem));
            }
        });
    }

    @Override
    public Jwt decode(String token) {
        SignedJWT jwt;
        JWTClaimsSet claims;
        try {
            jwt = SignedJWT.parse(token);
            claims = jwt.getJWTClaimsSet();
        } catch (ParseException e) {
            throw new BadJwtException("malformed token");
        }
        if (!JWSAlgorithm.ES256.equals(jwt.getHeader().getAlgorithm())) {
            throw new BadJwtException("only ES256 is accepted");
        }
        String issuer = claims.getIssuer();
        ECDSAVerifier verifier = issuer == null ? null : verifiers.get(issuer);
        if (verifier == null) {
            throw new BadJwtException("unknown issuer");
        }
        try {
            if (!jwt.verify(verifier)) {
                throw new BadJwtException("bad signature");
            }
        } catch (JOSEException e) {
            throw new BadJwtException("bad signature");
        }
        if (claims.getAudience() == null || !claims.getAudience().contains(props.audience())) {
            throw new BadJwtException("wrong audience");
        }
        if (claims.getIssueTime() == null || claims.getExpirationTime() == null) {
            throw new BadJwtException("iat and exp are required");
        }
        Instant now = clock.instant();
        Instant iat = claims.getIssueTime().toInstant();
        Instant exp = claims.getExpirationTime().toInstant();
        if (exp.plus(props.clockSkew()).isBefore(now)) {
            throw new BadJwtException("token expired");
        }
        if (iat.minus(props.clockSkew()).isAfter(now)) {
            throw new BadJwtException("token issued in the future");
        }
        if (exp.isAfter(iat.plus(props.maxLifetime()))) {
            throw new BadJwtException("token lifetime exceeds " + props.maxLifetime());
        }
        return Jwt.withTokenValue(token)
                .headers(h -> h.putAll(jwt.getHeader().toJSONObject()))
                .claims(c -> c.putAll(claims.getClaims()))
                .issuedAt(iat)
                .expiresAt(exp)
                .build();
    }

    private static ECDSAVerifier verifier(String issuer, String pem) {
        try {
            String body = pem.replaceAll("-----(BEGIN|END) PUBLIC KEY-----", "").replaceAll("\\s", "");
            var key = (ECPublicKey) KeyFactory.getInstance("EC")
                    .generatePublic(new X509EncodedKeySpec(Base64.getDecoder().decode(body)));
            return new ECDSAVerifier(key);
        } catch (Exception e) {
            throw new IllegalStateException("invalid public key for internal issuer " + issuer, e);
        }
    }
}
