package ticketing.identity;

import static org.assertj.core.api.Assertions.assertThat;

import com.nimbusds.jwt.SignedJWT;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.HashMap;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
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
class OrganisationIntegrationTests {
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
    void adminApprovalDrivesVerificationRpcAndRejectionWorks() throws Exception {
        String ownerId = register("owner@example.com", "password123");
        String ownerToken = signIn("owner@example.com", "password123", null);

        HttpResponse<String> create = post("/api/v1/identity/organisations",
            Map.of("name", "Nairobi Events"), ownerToken);
        assertThat(create.statusCode()).isEqualTo(201);
        JsonNode org = objectMapper.readTree(create.body());
        String orgId = org.get("org_id").asText();
        assertThat(org.get("status").asText()).isEqualTo("pending");

        JsonNode approval = rpc("/internal/rpc/check-organiser-approval",
            Map.of("org_id", orgId, "request_id", UUID.randomUUID().toString()));
        assertThat(approval.get("approved").asBoolean()).isFalse();
        assertThat(approval.get("active_member").asBoolean()).isTrue();
        assertThat(approval.get("role").asText()).isEqualTo("owner");

        JsonNode staffPending = rpc("/internal/rpc/verify-staff",
            Map.of("user_id", ownerId, "org_id", orgId, "request_id", UUID.randomUUID().toString()));
        assertThat(staffPending.get("verified").asBoolean()).isFalse();
        assertThat(staffPending.get("active_member").asBoolean()).isTrue();
        assertThat(staffPending.get("role").asText()).isEqualTo("owner");

        HttpResponse<String> normalUserDecision = post("/api/v1/identity/admin/organisers/approve",
            Map.of("org_id", orgId, "decision", "approve"), ownerToken);
        assertThat(normalUserDecision.statusCode()).isEqualTo(403);

        jdbc.update("UPDATE users SET is_admin = true WHERE id = ?::uuid", ownerId);
        HttpResponse<String> approve = post("/api/v1/identity/admin/organisers/approve",
            Map.of("org_id", orgId, "decision", "approve"), ownerToken);
        assertThat(approve.statusCode()).isEqualTo(204);

        JsonNode approved = rpc("/internal/rpc/check-organiser-approval",
            Map.of("org_id", orgId, "request_id", UUID.randomUUID().toString()));
        assertThat(approved.get("approved").asBoolean()).isTrue();

        JsonNode staffApproved = rpc("/api/v1/identity/internal/rpc/verify-staff",
            Map.of("user_id", ownerId, "org_id", orgId, "request_id", UUID.randomUUID().toString()));
        assertThat(staffApproved.get("verified").asBoolean()).isTrue();
        assertThat(staffApproved.get("active_member").asBoolean()).isTrue();

        HttpResponse<String> reject = post("/api/v1/identity/admin/organisers/approve",
            Map.of("org_id", orgId, "decision", "reject"), ownerToken);
        assertThat(reject.statusCode()).isEqualTo(204);
        JsonNode rejected = rpc("/internal/rpc/check-organiser-approval",
            Map.of("org_id", orgId, "request_id", UUID.randomUUID().toString()));
        assertThat(rejected.get("approved").asBoolean()).isFalse();

        JsonNode unknown = rpc("/internal/rpc/check-organiser-approval",
            Map.of("org_id", UUID.randomUUID().toString(), "request_id", UUID.randomUUID().toString()));
        assertThat(unknown.get("approved").asBoolean()).isFalse();
        assertThat(unknown.get("active_member").asBoolean()).isFalse();
        assertThat(unknown.get("role").asText()).isEmpty();
    }

    @Test
    void memberManagementEnforcesRolesAndRefusesLastSelfRemoval() throws Exception {
        String ownerId = register("orgowner@example.com", "password123");
        String staffId = register("orgstaff@example.com", "password123");
        String outsiderId = register("outsider@example.com", "password123");
        String ownerToken = signIn("orgowner@example.com", "password123", null);
        String outsiderToken = signIn("outsider@example.com", "password123", null);
        String orgId = objectMapper.readTree(post("/api/v1/identity/organisations",
            Map.of("name", "Mombasa Events"), ownerToken).body()).get("org_id").asText();

        HttpResponse<String> lastSelfRemove = delete("/api/v1/identity/organisations/" + orgId + "/members",
            Map.of("user_id", ownerId), ownerToken);
        assertThat(lastSelfRemove.statusCode()).isEqualTo(409);
        assertThat(objectMapper.readTree(lastSelfRemove.body()).get("code").asText()).isEqualTo("identity.last_member");

        HttpResponse<String> outsiderAdd = post("/api/v1/identity/organisations/" + orgId + "/members",
            Map.of("user_id", staffId, "role", "staff"), outsiderToken);
        assertThat(outsiderAdd.statusCode()).isEqualTo(403);

        HttpResponse<String> add = post("/api/v1/identity/organisations/" + orgId + "/members",
            Map.of("user_id", staffId, "role", "staff"), ownerToken);
        assertThat(add.statusCode()).isEqualTo(201);

        jdbc.update("UPDATE users SET is_admin = true WHERE id = ?::uuid", ownerId);
        assertThat(post("/api/v1/identity/admin/organisers/approve",
            Map.of("org_id", orgId, "decision", "approve"), ownerToken).statusCode()).isEqualTo(204);

        JsonNode verified = rpc("/internal/rpc/verify-staff",
            Map.of("user_id", staffId, "org_id", orgId, "request_id", UUID.randomUUID().toString()));
        assertThat(verified.get("verified").asBoolean()).isTrue();
        assertThat(verified.get("role").asText()).isEqualTo("staff");

        HttpResponse<String> remove = delete("/api/v1/identity/organisations/" + orgId + "/members",
            Map.of("user_id", staffId), ownerToken);
        assertThat(remove.statusCode()).isEqualTo(204);

        JsonNode afterRemove = rpc("/internal/rpc/verify-staff",
            Map.of("user_id", staffId, "org_id", orgId, "request_id", UUID.randomUUID().toString()));
        assertThat(afterRemove.get("verified").asBoolean()).isFalse();
        assertThat(afterRemove.get("active_member").asBoolean()).isFalse();
        assertThat(outsiderId).isNotBlank();
    }

    @Test
    void multiOrganisationUsersSelectOrgIdAtSignIn() throws Exception {
        register("multi@example.com", "password123");
        String token = signIn("multi@example.com", "password123", null);
        String orgA = objectMapper.readTree(post("/api/v1/identity/organisations",
            Map.of("name", "Org A"), token).body()).get("org_id").asText();
        String orgB = objectMapper.readTree(post("/api/v1/identity/organisations",
            Map.of("name", "Org B"), token).body()).get("org_id").asText();
        assertThat(orgA).isNotEqualTo(orgB);

        String noOrgToken = signIn("multi@example.com", "password123", null);
        assertThat(SignedJWT.parse(noOrgToken).getJWTClaimsSet().getStringClaim("org_id")).isNull();

        String orgAToken = signIn("multi@example.com", "password123", orgA);
        assertThat(SignedJWT.parse(orgAToken).getJWTClaimsSet().getStringClaim("org_id")).isEqualTo(orgA);

        HttpResponse<String> nonMember = post("/api/v1/identity/sign-in",
            Map.of("email", "multi@example.com", "password", "password123", "org_id", UUID.randomUUID().toString()),
            null);
        assertThat(nonMember.statusCode()).isEqualTo(403);

        HttpResponse<String> list = get("/api/v1/identity/organisations", token);
        assertThat(list.statusCode()).isEqualTo(200);
        JsonNode items = objectMapper.readTree(list.body()).get("items");
        assertThat(items.size()).isEqualTo(2);
    }

    private String register(String email, String password) throws Exception {
        HttpResponse<String> response = post("/api/v1/identity/register",
            Map.of("email", email, "password", password), null);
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

    private String signIn(String email, String password, String orgId) throws Exception {
        Map<String, String> body = new HashMap<>();
        body.put("email", email);
        body.put("password", password);
        if (orgId != null) {
            body.put("org_id", orgId);
        }
        HttpResponse<String> response = post("/api/v1/identity/sign-in", body, null);
        assertThat(response.statusCode()).isEqualTo(200);
        return objectMapper.readTree(response.body()).get("session_token").asText();
    }

    private JsonNode rpc(String path, Map<String, Object> body) throws Exception {
        HttpResponse<String> response = post(path, body, null);
        assertThat(response.statusCode()).isEqualTo(200);
        return objectMapper.readTree(response.body());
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

    private HttpResponse<String> delete(String path, Object body, String token) throws Exception {
        String json = objectMapper.writeValueAsString(body);
        HttpRequest.Builder builder = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .method("DELETE", HttpRequest.BodyPublishers.ofString(json));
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
