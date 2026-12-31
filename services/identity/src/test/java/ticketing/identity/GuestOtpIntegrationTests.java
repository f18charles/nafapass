package ticketing.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Set;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.system.CapturedOutput;
import org.springframework.boot.test.system.OutputCaptureExtension;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "identity.password.bcrypt-strength=4",
        "identity.outbox-poll-ms=3600000"
    }
)
@ExtendWith(OutputCaptureExtension.class)
class GuestOtpIntegrationTests {
    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    ObjectMapper objectMapper;

    private final HttpClient client = HttpClient.newHttpClient();

    @BeforeEach
    void clean() {
        jdbc.update("DELETE FROM outbox");
        jdbc.update("DELETE FROM organisation_members");
        jdbc.update("DELETE FROM organisations");
        jdbc.update("DELETE FROM users");
        Set<String> keys = redis.keys("identity:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void normalisesPhoneBeforeStoringAndAllowsThreeTriesOnceOnly(CapturedOutput output) throws Exception {
        HttpResponse<String> request = post("/api/v1/identity/guest/otp", Map.of("phone", "0712345678"), null, null);
        assertThat(request.statusCode()).isEqualTo(202);
        assertThat(jdbc.queryForObject(
            "SELECT payload->'data'->>'recipient' FROM outbox WHERE payload->'data'->>'template' = 'guest_otp' ORDER BY id DESC LIMIT 1",
            String.class)).isEqualTo("+254712345678");
        String aggregateId = jdbc.queryForObject(
            "SELECT payload->>'aggregate_id' FROM outbox WHERE payload->'data'->>'template' = 'guest_otp' ORDER BY id DESC LIMIT 1",
            String.class);
        java.util.UUID.fromString(aggregateId);
        String code = latestOtpCode("+254712345678");
        assertThat(code).hasSize(6);
        assertThat(output.getAll()).doesNotContain(code);

        // Three wrong tries invalidate the code.
        assertThat(verify("0712345678", "000000").statusCode()).isEqualTo(400);
        assertThat(verify("0712345678", "000001").statusCode()).isEqualTo(400);
        assertThat(verify("0712345678", "000002").statusCode()).isEqualTo(400);
        assertThat(verify("+254712345678", code).statusCode()).isEqualTo(400);

        // New code verified with the alternate format succeeds once.
        assertThat(post("/api/v1/identity/guest/otp", Map.of("phone", "+254712345678"), null, null).statusCode())
            .isEqualTo(202);
        String freshCode = latestOtpCode("+254712345678");
        HttpResponse<String> verified = verify("0712345678", freshCode);
        assertThat(verified.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(verified.body());
        assertThat(body.get("phone").asText()).isEqualTo("+254712345678");
        String guestToken = body.get("guest_token").asText();
        SignedJWT jwt = SignedJWT.parse(guestToken);
        assertThat(jwt.getJWTClaimsSet().getStringClaim("kind")).isEqualTo("guest");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("phone")).isEqualTo("+254712345678");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("national_id")).isEqualTo("ID-0712345678");
        assertThat(jwt.getJWTClaimsSet().getSubject()).isEqualTo("+254712345678");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("org_id")).isNull();

        // Single-use: same code rejected on second verify.
        assertThat(verify("0712345678", freshCode).statusCode()).isEqualTo(400);
    }

    @Test
    void guestTokenIsBoundToPhoneAndCannotUseSessionEndpoints() throws Exception {
        assertThat(post("/api/v1/identity/guest/otp", Map.of("phone", "0722000001"), null, null).statusCode())
            .isEqualTo(202);
        String codeA = latestOtpCode("+254722000001");
        HttpResponse<String> verifiedA = verify("0722000001", codeA);
        assertThat(verifiedA.statusCode()).isEqualTo(200);
        String tokenA = objectMapper.readTree(verifiedA.body()).get("guest_token").asText();

        assertThat(post("/api/v1/identity/guest/otp", Map.of("phone", "0722000002"), null, null).statusCode())
            .isEqualTo(202);
        String codeB = latestOtpCode("+254722000002");
        HttpResponse<String> verifiedB = verify("0722000002", codeB);
        assertThat(verifiedB.statusCode()).isEqualTo(200);
        String tokenB = objectMapper.readTree(verifiedB.body()).get("guest_token").asText();

        assertThat(SignedJWT.parse(tokenA).getJWTClaimsSet().getStringClaim("phone")).isEqualTo("+254722000001");
        assertThat(SignedJWT.parse(tokenB).getJWTClaimsSet().getStringClaim("phone")).isEqualTo("+254722000002");

        HttpResponse<String> accountPhone = post("/api/v1/identity/account/phone",
            Map.of("phone", "0722000001"), tokenA, null);
        assertThat(accountPhone.statusCode()).isEqualTo(403);
    }

    @Test
    void accountPhoneIsOnlyVerifiedAfterOtpVerification() throws Exception {
        // Guest verifies phone first, then registers an account with the same phone.
        assertThat(post("/api/v1/identity/guest/otp", Map.of("phone", "0712345678"), null, null).statusCode())
            .isEqualTo(202);
        String guestCode = latestOtpCode("+254712345678");
        assertThat(verify("0712345678", guestCode).statusCode()).isEqualTo(200);

        HttpResponse<String> register = post("/api/v1/identity/register",
            Map.of("email", "frank@example.com", "password", "password123", "phone", "0712345678"), null, null);
        assertThat(register.statusCode()).isEqualTo(201);
        verifyEmail("frank@example.com");

        Map<String, Object> userBefore = jdbc.queryForMap(
            "SELECT phone, phone_verified_at FROM users WHERE email_normalized = 'frank@example.com'");
        assertThat(userBefore.get("phone")).isEqualTo("+254712345678");
        assertThat(userBefore.get("phone_verified_at")).isNull();

        String tokenBefore = signIn("frank@example.com", "password123");
        assertThat(SignedJWT.parse(tokenBefore).getJWTClaimsSet().getStringClaim("phone")).isNull();

        assertThat(post("/api/v1/identity/guest/otp", Map.of("phone", "0712345678"), null, null).statusCode())
            .isEqualTo(202);
        String code = latestOtpCode("+254712345678");
        HttpResponse<String> verify = post("/api/v1/identity/account/phone/verify",
            Map.of("phone", "+254712345678", "code", code), tokenBefore, null);
        assertThat(verify.statusCode()).isEqualTo(204);

        Map<String, Object> userAfter = jdbc.queryForMap(
            "SELECT phone, phone_verified_at FROM users WHERE email_normalized = 'frank@example.com'");
        assertThat(userAfter.get("phone_verified_at")).isNotNull();

        String tokenAfter = signIn("frank@example.com", "password123");
        assertThat(SignedJWT.parse(tokenAfter).getJWTClaimsSet().getStringClaim("phone"))
            .isEqualTo("+254712345678");
    }

    private String signIn(String email, String password) throws Exception {
        HttpResponse<String> response = post("/api/v1/identity/sign-in",
            Map.of("email", email, "password", password), null, null);
        assertThat(response.statusCode()).isEqualTo(200);
        return objectMapper.readTree(response.body()).get("session_token").asText();
    }

    private void verifyEmail(String email) throws Exception {
        String token = jdbc.queryForObject(
            """
            SELECT payload->'data'->'payload'->>'token'
            FROM outbox
            WHERE payload->'data'->>'template' = 'email_verification'
              AND payload->'data'->>'recipient' = ?
            ORDER BY id DESC LIMIT 1
            """,
            String.class,
            email
        );
        assertThat(post("/api/v1/identity/email/verify", Map.of("token", token), null, null).statusCode())
            .isEqualTo(204);
    }

    private String latestOtpCode(String phone) {
        return jdbc.queryForObject(
            """
            SELECT payload->'data'->'payload'->>'code'
            FROM outbox
            WHERE payload->'data'->>'template' = 'guest_otp'
              AND payload->'data'->>'recipient' = ?
            ORDER BY id DESC LIMIT 1
            """,
            String.class,
            phone
        );
    }

    private HttpResponse<String> verify(String phone, String code) throws Exception {
        return post(
            "/api/v1/identity/guest/verify",
            Map.of("phone", phone, "code", code, "national_id", "ID-" + phone),
            null,
            null
        );
    }

    private HttpResponse<String> post(String path, Object body, String token, String forwardedFor) throws Exception {
        String json = objectMapper.writeValueAsString(body);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        if (forwardedFor != null) {
            builder.header("X-Forwarded-For", forwardedFor);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
