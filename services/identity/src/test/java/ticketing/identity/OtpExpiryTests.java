package ticketing.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.Map;
import java.util.Set;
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
        "identity.otp.ttl=PT1S"
    }
)
class OtpExpiryTests {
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
    void expiredCodeCannotBeUsed() throws Exception {
        Set<String> keys = redis.keys("identity:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
        jdbc.update("DELETE FROM outbox");
        post("/api/v1/identity/guest/otp", Map.of("phone", "0733000001"));
        String code = jdbc.queryForObject(
            "SELECT payload->'data'->'payload'->>'code' FROM outbox WHERE payload->'data'->>'template' = 'guest_otp' ORDER BY id DESC LIMIT 1",
            String.class);
        Thread.sleep(1200);
        HttpResponse<String> verify = post("/api/v1/identity/guest/verify",
            Map.of("phone", "0733000001", "code", code, "national_id", "ID-0733000001"));
        assertThat(verify.statusCode()).isEqualTo(400);
    }

    private HttpResponse<String> post(String path, Object body) throws Exception {
        String json = objectMapper.writeValueAsString(body);
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + path))
            .header("Content-Type", "application/json")
            .POST(HttpRequest.BodyPublishers.ofString(json))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
