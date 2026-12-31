package ticketing.identity.config;

import com.nimbusds.jose.JWSAlgorithm;
import com.nimbusds.jose.JWSHeader;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.crypto.RSASSAVerifier;
import com.nimbusds.jose.jwk.JWK;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.security.KeyFactory;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.interfaces.RSAPrivateCrtKey;
import java.security.interfaces.RSAPrivateKey;
import java.security.interfaces.RSAPublicKey;
import java.security.spec.PKCS8EncodedKeySpec;
import java.security.spec.RSAPublicKeySpec;
import java.security.spec.X509EncodedKeySpec;
import java.text.ParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;

@Component
public class SigningKeyService {
    private final RSAKey currentKey;
    private final List<RSAKey> publicKeys;

    public SigningKeyService(IdentityProperties properties) {
        IdentityProperties.Jwt jwt = properties.getJwt();
        RSAKey loadedCurrent = loadCurrentKey(jwt);
        if (loadedCurrent == null) {
            loadedCurrent = generateCurrentKey();
        }
        this.currentKey = loadedCurrent;
        List<RSAKey> keys = new ArrayList<>();
        keys.add(publicOnly(currentKey));
        for (String pem : jwt.getPreviousPublicKeyPems()) {
            if (StringUtils.hasText(pem)) {
                keys.add(publicKeyFromPem(pem));
            }
        }
        for (String file : jwt.getPreviousPublicKeyFiles()) {
            if (StringUtils.hasText(file)) {
                try {
                    keys.add(publicKeyFromPem(Files.readString(Path.of(file), StandardCharsets.UTF_8)));
                } catch (IOException e) {
                    throw new IllegalStateException("cannot read previous public key file", e);
                }
            }
        }
        this.publicKeys = List.copyOf(keys);
    }

    public String kid() {
        return currentKey.getKeyID();
    }

    public String sign(JWTClaimsSet claims) {
        try {
            JWSHeader header = new JWSHeader.Builder(JWSAlgorithm.RS256)
                .keyID(currentKey.getKeyID())
                .build();
            SignedJWT jwt = new SignedJWT(header, claims);
            jwt.sign(new RSASSASigner(currentKey.toRSAPrivateKey()));
            return jwt.serialize();
        } catch (Exception e) {
            throw new IllegalStateException("cannot sign token", e);
        }
    }

    public JWTClaimsSet verify(String token) throws ParseException {
        SignedJWT jwt = SignedJWT.parse(token);
        String kid = jwt.getHeader().getKeyID();
        if (kid == null || kid.isBlank()) {
            throw new IllegalArgumentException("missing signing key id");
        }
        RSAKey key = publicKeys.stream()
            .filter(candidate -> kid.equals(candidate.getKeyID()))
            .findFirst()
            .orElseThrow(() -> new IllegalArgumentException("unknown signing key"));
        try {
            if (!jwt.verify(new RSASSAVerifier(key.toRSAPublicKey()))) {
                throw new IllegalArgumentException("invalid token signature");
            }
        } catch (Exception e) {
            throw new IllegalArgumentException("invalid token signature", e);
        }
        return jwt.getJWTClaimsSet();
    }

    public Map<String, Object> jwks() {
        List<Map<String, Object>> keys = new ArrayList<>();
        for (RSAKey key : publicKeys) {
            Map<String, Object> map = new LinkedHashMap<>();
            JWK publicJwk = key.toPublicJWK();
            map.put("kty", publicJwk.getKeyType().getValue());
            map.put("kid", key.getKeyID());
            map.put("use", "sig");
            map.put("alg", "RS256");
            map.put("n", publicJwk.toRSAKey().getModulus().toString());
            map.put("e", publicJwk.toRSAKey().getPublicExponent().toString());
            keys.add(map);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("keys", keys);
        return body;
    }

    private static RSAKey loadCurrentKey(IdentityProperties.Jwt jwt) {
        String pem = jwt.getCurrentPrivateKeyPem();
        if (!StringUtils.hasText(pem) && StringUtils.hasText(jwt.getCurrentPrivateKeyFile())) {
            try {
                pem = Files.readString(Path.of(jwt.getCurrentPrivateKeyFile()), StandardCharsets.UTF_8);
            } catch (IOException e) {
                throw new IllegalStateException("cannot read current private key file", e);
            }
        }
        if (!StringUtils.hasText(pem)) {
            return null;
        }
        try {
            RSAPrivateKey privateKey = parsePrivateKey(pem);
            RSAPublicKey publicKey = derivePublicKey(privateKey);
            RSAKey bare = new RSAKey.Builder(publicKey).privateKey(privateKey).build();
            return new RSAKey.Builder(publicKey)
                .privateKey(privateKey)
                .keyID(bare.computeThumbprint().toString())
                .build();
        } catch (Exception e) {
            throw new IllegalStateException("invalid current signing key", e);
        }
    }

    private static RSAKey generateCurrentKey() {
        try {
            KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
            generator.initialize(2048);
            KeyPair pair = generator.generateKeyPair();
            RSAKey bare = new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate())
                .build();
            return new RSAKey.Builder((RSAPublicKey) pair.getPublic())
                .privateKey((RSAPrivateKey) pair.getPrivate())
                .keyID(bare.computeThumbprint().toString())
                .build();
        } catch (Exception e) {
            throw new IllegalStateException("cannot generate signing key", e);
        }
    }

    private static RSAKey publicKeyFromPem(String pem) {
        try {
            RSAPublicKey publicKey = parsePublicKey(pem);
            RSAKey bare = new RSAKey.Builder(publicKey).build();
            return new RSAKey.Builder(publicKey)
                .keyID(bare.computeThumbprint().toString())
                .build();
        } catch (Exception e) {
            throw new IllegalStateException("invalid previous public key", e);
        }
    }

    private static RSAKey publicOnly(RSAKey key) {
        try {
            return new RSAKey.Builder(key.toRSAPublicKey()).keyID(key.getKeyID()).build();
        } catch (Exception e) {
            throw new IllegalStateException("invalid signing key", e);
        }
    }

    private static RSAPrivateKey parsePrivateKey(String pem) throws Exception {
        byte[] der = decodePem(pem);
        KeyFactory factory = KeyFactory.getInstance("RSA");
        return (RSAPrivateKey) factory.generatePrivate(new PKCS8EncodedKeySpec(der));
    }

    private static RSAPublicKey parsePublicKey(String pem) throws Exception {
        byte[] der = decodePem(pem);
        KeyFactory factory = KeyFactory.getInstance("RSA");
        return (RSAPublicKey) factory.generatePublic(new X509EncodedKeySpec(der));
    }

    private static RSAPublicKey derivePublicKey(RSAPrivateKey privateKey) throws Exception {
        if (!(privateKey instanceof RSAPrivateCrtKey crt)) {
            throw new IllegalArgumentException("RSA private key must include CRT parameters");
        }
        RSAPublicKeySpec spec = new RSAPublicKeySpec(crt.getModulus(), crt.getPublicExponent());
        return (RSAPublicKey) KeyFactory.getInstance("RSA").generatePublic(spec);
    }

    private static byte[] decodePem(String pem) {
        String withoutHeaders = pem
            .replaceAll("-----BEGIN [A-Z ]+-----", "")
            .replaceAll("-----END [A-Z ]+-----", "")
            .replaceAll("\\s", "");
        return Base64.getDecoder().decode(withoutHeaders);
    }
}
