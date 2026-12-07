package ai.researchworkspace.common.repository;

import ai.researchworkspace.common.domain.CoreKeyProperties;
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
import java.util.Base64;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The Core API's own ES256 key pair (blueprint Ch.19.6), loaded once from {@code rw.core.private-key/public-key}.
 * It signs execution grant tokens and the service tokens the Core sends to the runtime. Blank keys give a throw-away
 * pair: one local instance only, and the runtime (which holds the configured public key) will refuse its tokens.
 */
@Component
public class CoreKeys {
    public static final String ISSUER = "core-api";
    private static final Logger log = LoggerFactory.getLogger(CoreKeys.class);

    private final ECDSASigner signer;
    private final ECDSAVerifier verifier;

    public CoreKeys(CoreKeyProperties keys) {
        try {
            ECPrivateKey priv;
            ECPublicKey pub;
            if (blank(keys.privateKey()) || blank(keys.publicKey())) {
                log.warn("rw.core.private-key/public-key not set: using a throw-away key pair; grant tokens will not "
                        + "survive a restart or work across instances, and the runtime will refuse Core service "
                        + "tokens (run scripts/gen-dev-keys.sh)");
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

    /** Signs the claims as an ES256 JWT. */
    public String sign(JWTClaimsSet claims) {
        try {
            SignedJWT jwt = new SignedJWT(new JWSHeader(JWSAlgorithm.ES256), claims);
            jwt.sign(signer);
            return jwt.serialize();
        } catch (JOSEException e) {
            throw new IllegalStateException(e);
        }
    }

    /** True if the token carries an ES256 signature made with this key pair. */
    public boolean verify(SignedJWT jwt) throws JOSEException {
        return JWSAlgorithm.ES256.equals(jwt.getHeader().getAlgorithm()) && jwt.verify(verifier);
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static byte[] der(String pem) {
        return Base64.getDecoder().decode(pem.replaceAll("-----(BEGIN|END) [A-Z ]+-----", "").replaceAll("\\s", ""));
    }
}
