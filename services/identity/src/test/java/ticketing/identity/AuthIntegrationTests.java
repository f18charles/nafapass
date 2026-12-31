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
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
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
class AuthIntegrationTests {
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
    void duplicateEmailInDifferentCaseIsRejectedWithSameMessage() throws Exception {
        HttpResponse<String> first = post("/api/v1/identity/register",
            Map.of("email", "Alice@Example.com", "password", "password123"), null);
        assertThat(first.statusCode()).isEqualTo(201);

        HttpResponse<String> duplicate = post("/api/v1/identity/register",
            Map.of("email", "alice@example.com", "password", "password123"), null);
        assertThat(duplicate.statusCode()).isEqualTo(409);
        JsonNode duplicateBody = objectMapper.readTree(duplicate.body());
        assertThat(duplicateBody.get("code").asText()).isEqualTo("identity.email_taken");
        assertThat(duplicateBody.get("message").asText()).isEqualTo("email already registered");

        HttpResponse<String> again = post("/api/v1/identity/register",
            Map.of("email", "ALICE@example.com", "password", "password123"), null);
        assertThat(again.statusCode()).isEqualTo(409);
        JsonNode againBody = objectMapper.readTree(again.body());
        assertThat(againBody.get("code").asText()).isEqualTo("identity.email_taken");
        assertThat(againBody.get("message").asText()).isEqualTo("email already registered");
    }

    @Test
    void signInIssuesShortLivedSessionTokenAndPublishesJwks() throws Exception {
        registerAndVerify("bob@example.com", "password123", null);

        HttpResponse<String> signIn = post("/api/v1/identity/sign-in",
            Map.of("email", "bob@example.com", "password", "password123"), null);
        assertThat(signIn.statusCode()).isEqualTo(200);
        JsonNode body = objectMapper.readTree(signIn.body());
        String token = body.get("session_token").asText();
        SignedJWT jwt = SignedJWT.parse(token);
        assertThat(jwt.getJWTClaimsSet().getIssuer()).isEqualTo("nafapass-identity");
        assertThat(jwt.getJWTClaimsSet().getStringClaim("kind")).isEqualTo("session");
        assertThat(jwt.getJWTClaimsSet().getSubject()).isNotBlank();
        assertThat(jwt.getJWTClaimsSet().getExpirationTime()).isNotNull();

        HttpResponse<String> jwks = get("/api/v1/identity/.well-known/jwks.json", null);
        assertThat(jwks.statusCode()).isEqualTo(200);
        JsonNode key = objectMapper.readTree(jwks.body()).get("keys").get(0);
        assertThat(key.get("kty").asText()).isEqualTo("RSA");
        assertThat(key.get("kid").asText()).isNotBlank();
        assertThat(key.get("n").asText()).isNotBlank();
        assertThat(key.get("e").asText()).isNotBlank();

        HttpResponse<String> protectedRoute = get("/api/v1/identity/organisations", token);
        assertThat(protectedRoute.statusCode()).isNotEqualTo(401);
    }

    @Test
    void adminClaimIsPresentOnlyForPlatformAdmins() throws Exception {
        String userId = registerAndVerify("admin-claim@example.com", "password123", null);
        HttpResponse<String> normal = post("/api/v1/identity/sign-in",
            Map.of("email", "admin-claim@example.com", "password", "password123"), null);
        SignedJWT normalJwt = SignedJWT.parse(objectMapper.readTree(normal.body()).get("session_token").asText());
        assertThat(normalJwt.getJWTClaimsSet().getClaim("admin")).isNull();

        jdbc.update("UPDATE users SET is_admin = true WHERE id = ?::uuid", userId);
        HttpResponse<String> admin = post("/api/v1/identity/sign-in",
            Map.of("email", "admin-claim@example.com", "password", "password123"), null);
        SignedJWT adminJwt = SignedJWT.parse(objectMapper.readTree(admin.body()).get("session_token").asText());
        assertThat(adminJwt.getJWTClaimsSet().getBooleanClaim("admin")).isTrue();
    }

    @Test
    void passwordResetConsumesTokenOnceAndEndsExistingSessions() throws Exception {
        registerAndVerify("carol@example.com", "oldpassword", null);
        HttpResponse<String> signIn = post("/api/v1/identity/sign-in",
            Map.of("email", "carol@example.com", "password", "oldpassword"), null);
        String oldToken = objectMapper.readTree(signIn.body()).get("session_token").asText();
        assertThat(get("/api/v1/identity/organisations", oldToken).statusCode()).isNotEqualTo(401);

        HttpResponse<String> request = post("/api/v1/identity/password-reset",
            Map.of("email", "carol@example.com"), null);
        assertThat(request.statusCode()).isEqualTo(202);
        String resetToken = latestOutboxToken("password_reset", "carol@example.com");
        assertThat(resetToken).isNotBlank();

        HttpResponse<String> confirm = post("/api/v1/identity/password-reset/confirm",
            Map.of("token", resetToken, "new_password", "newpassword"), null);
        assertThat(confirm.statusCode()).isEqualTo(204);

        HttpResponse<String> reuse = post("/api/v1/identity/password-reset/confirm",
            Map.of("token", resetToken, "new_password", "anotherpassword"), null);
        assertThat(reuse.statusCode()).isEqualTo(400);

        assertThat(get("/api/v1/identity/organisations", oldToken).statusCode()).isEqualTo(401);

        HttpResponse<String> oldSignIn = post("/api/v1/identity/sign-in",
            Map.of("email", "carol@example.com", "password", "oldpassword"), null);
        assertThat(oldSignIn.statusCode()).isEqualTo(401);

        HttpResponse<String> newSignIn = post("/api/v1/identity/sign-in",
            Map.of("email", "carol@example.com", "password", "newpassword"), null);
        assertThat(newSignIn.statusCode()).isEqualTo(200);
    }

    @Test
    void resetRequestIsGenericForUnknownEmail() throws Exception {
        HttpResponse<String> response = post("/api/v1/identity/password-reset",
            Map.of("email", "missing@example.com"), null);
        assertThat(response.statusCode()).isEqualTo(202);
        assertThat(response.body()).isEmpty();
    }

    @Test
    void signInRejectsUnverifiedEmailAndWrongPassword() throws Exception {
        post("/api/v1/identity/register", Map.of("email", "dave@example.com", "password", "password123"), null);
        HttpResponse<String> unverified = post("/api/v1/identity/sign-in",
            Map.of("email", "dave@example.com", "password", "password123"), null);
        assertThat(unverified.statusCode()).isEqualTo(403);

        registerAndVerify("erin@example.com", "password123", null);
        HttpResponse<String> wrong = post("/api/v1/identity/sign-in",
            Map.of("email", "erin@example.com", "password", "wrong"), null);
        assertThat(wrong.statusCode()).isEqualTo(401);
    }

    private String registerAndVerify(String email, String password, String phone) throws Exception {
        Map<String, String> body = new java.util.HashMap<>();
        body.put("email", email);
        body.put("password", password);
        if (phone != null) {
            body.put("phone", phone);
        }
        HttpResponse<String> register = post("/api/v1/identity/register", body, null);
        assertThat(register.statusCode()).isEqualTo(201);
        String token = latestOutboxToken("email_verification", email);
        assertThat(token).isNotBlank();
        HttpResponse<String> verify = post("/api/v1/identity/email/verify", Map.of("token", token), null);
        assertThat(verify.statusCode()).isEqualTo(204);
        return objectMapper.readTree(register.body()).get("user_id").asText();
    }

    private String latestOutboxToken(String template, String recipient) {
        return jdbc.queryForObject(
            """
            SELECT payload->'data'->'payload'->>'token'
            FROM outbox
            WHERE payload->'data'->>'template' = ?
              AND payload->'data'->>'recipient' = ?
            ORDER BY id DESC LIMIT 1
            """,
            String.class,
            template,
            recipient
        );
    }

    private HttpResponse<String> post(String path, Object body, String token) throws Exception {
        String json = objectMapper.writeValueAsString(body);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path)).GET();
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
