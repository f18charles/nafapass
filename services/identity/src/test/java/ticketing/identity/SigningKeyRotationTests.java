package ticketing.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.util.Base64;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import ticketing.identity.config.IdentityProperties;
import ticketing.identity.config.SigningKeyService;

class SigningKeyRotationTests {
    @Test
    void publishesCurrentAndPreviousPublicKeysDuringOverlap() throws Exception {
        KeyPair current = generate();
        KeyPair previous = generate();

        IdentityProperties properties = new IdentityProperties();
        properties.getJwt().setCurrentPrivateKeyPem(privatePem(current));
        properties.getJwt().setPreviousPublicKeyPems(List.of(publicPem(previous)));

        SigningKeyService service = new SigningKeyService(properties);
        Map<String, Object> jwks = service.jwks();
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> keys = (List<Map<String, Object>>) jwks.get("keys");
        assertThat(keys).hasSize(2);
        assertThat(keys.stream().map(k -> k.get("kid")).map(Object::toString).distinct().count()).isEqualTo(2);
        assertThat(keys).allSatisfy(key -> {
            assertThat(key.get("kty")).isEqualTo("RSA");
            assertThat(key.get("n")).isNotNull();
            assertThat(key.get("e")).isNotNull();
        });
        assertThat(keys.stream().map(k -> k.get("kid").toString())).contains(service.kid());
    }

    private static KeyPair generate() throws Exception {
        KeyPairGenerator generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(2048);
        return generator.generateKeyPair();
    }

    private static String privatePem(KeyPair pair) {
        return "-----BEGIN PRIVATE KEY-----\n"
            + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPrivate().getEncoded())
            + "\n-----END PRIVATE KEY-----\n";
    }

    private static String publicPem(KeyPair pair) {
        return "-----BEGIN PUBLIC KEY-----\n"
            + Base64.getMimeEncoder(64, "\n".getBytes()).encodeToString(pair.getPublic().getEncoded())
            + "\n-----END PUBLIC KEY-----\n";
    }
}
