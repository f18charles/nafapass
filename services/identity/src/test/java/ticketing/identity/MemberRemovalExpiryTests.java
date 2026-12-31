package ticketing.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "identity.password.bcrypt-strength=4",
        "identity.outbox-poll-ms=3600000",
        "identity.jwt.session-ttl=PT1S"
    }
)
class MemberRemovalExpiryTests {
    @LocalServerPort
    int port;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    StringRedisTemplate redis;

    @Autowired
    ObjectMapper objectMapper;

    private final HttpClient client = HttpClient.newHttpClient();

    @Test
    void removedMemberLosesAccessWhenShortTokenExpires() throws Exception {
        Set<String> keys = redis.keys("identity:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
        jdbc.update("DELETE FROM outbox");
        jdbc.update("DELETE FROM organisation_members");
        jdbc.update("DELETE FROM organisations");
        jdbc.update("DELETE FROM users");

        String ownerId = register("shortowner@example.com");
        String staffId = register("shortstaff@example.com");
        String ownerToken = signIn("shortowner@example.com", null);
        String orgId = objectMapper.readTree(post("/api/v1/identity/organisations",
            Map.of("name", "Short Org"), ownerToken).body()).get("org_id").asText();
        assertThat(post("/api/v1/identity/organisations/" + orgId + "/members",
            Map.of("user_id", staffId, "role", "staff"), ownerToken).statusCode()).isEqualTo(201);

        String staffToken = signIn("shortstaff@example.com", orgId);
        assertThat(get("/api/v1/identity/organisations", staffToken).statusCode()).isEqualTo(200);

        HttpRequest remove = HttpRequest.newBuilder(
                URI.create("http://localhost:" + port + "/api/v1/identity/organisations/" + orgId + "/members"))
            .header("Content-Type", "application/json")
            .header("Authorization", "Bearer " + ownerToken)
            .method("DELETE", HttpRequest.BodyPublishers.ofString(
                objectMapper.writeValueAsString(Map.of("user_id", staffId))))
            .build();
        assertThat(client.send(remove, HttpResponse.BodyHandlers.ofString()).statusCode()).isEqualTo(204);

        String rpcJson = objectMapper.writeValueAsString(Map.of(
            "user_id", staffId, "org_id", orgId, "request_id", UUID.randomUUID().toString()));
        HttpRequest rpc = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/internal/rpc/verify-staff"))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(rpcJson))
            .build();
        HttpResponse<String> afterRemove = client.send(rpc, HttpResponse.BodyHandlers.ofString());
        assertThat(afterRemove.body()).contains("\"verified\":false");
        assertThat(afterRemove.body()).contains("\"active_member\":false");

        Thread.sleep(1300);
        assertThat(get("/api/v1/identity/organisations", staffToken).statusCode()).isEqualTo(401);
        assertThat(ownerId).isNotBlank();
    }

    private String register(String email) throws Exception {
        HttpResponse<String> response = post("/api/v1/identity/register",
            Map.of("email", email, "password", "password123"), null);
        assertThat(response.statusCode()).isEqualTo(201);
        String userId = objectMapper.readTree(response.body()).get("user_id").asText();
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
        assertThat(post("/api/v1/identity/email/verify", Map.of("token", token), null).statusCode()).isEqualTo(204);
        return userId;
    }

    private String signIn(String email, String orgId) throws Exception {
        Map<String, String> body = new java.util.HashMap<>();
        body.put("email", email);
        body.put("password", "password123");
        if (orgId != null) {
            body.put("org_id", orgId);
        }
        HttpResponse<String> response = post("/api/v1/identity/sign-in", body, null);
        assertThat(response.statusCode()).isEqualTo(200);
        return objectMapper.readTree(response.body()).get("session_token").asText();
    }

    private HttpResponse<String> post(String path, Object body, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(objectMapper.writeValueAsString(body)));
        if (token != null) {
            builder.header("Authorization", "Bearer " + token);
        }
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Authorization", "Bearer " + token)
            .GET();
        return client.send(builder.build(), HttpResponse.BodyHandlers.ofString());
    }
}
