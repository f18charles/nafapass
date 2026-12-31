package ticketing.identity;

import static org.assertj.core.api.Assertions.assertThat;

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
import tools.jackson.databind.ObjectMapper;

@SpringBootTest(
    webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
    properties = {
        "identity.password.bcrypt-strength=4",
        "identity.outbox-poll-ms=3600000",
        "identity.otp.phone-limit=2",
        "identity.otp.ip-limit=3",
        "identity.otp.spend-cap=4",
        "identity.otp.phone-window=PT10M",
        "identity.otp.ip-window=PT10M",
        "identity.otp.spend-window=PT10M"
    }
)
class OtpRateLimitTests {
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
        Set<String> keys = redis.keys("identity:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void limitsPerPhoneAcrossNormalisedFormats() throws Exception {
        assertThat(requestOtp("0711000001", "198.51.100.1").statusCode()).isEqualTo(202);
        assertThat(requestOtp("+254711000001", "198.51.100.2").statusCode()).isEqualTo(202);
        assertThat(requestOtp("254711000001", "198.51.100.3").statusCode()).isEqualTo(429);
    }

    @Test
    void limitsPerAddress() throws Exception {
        assertThat(requestOtp("0711000011", "203.0.113.10").statusCode()).isEqualTo(202);
        assertThat(requestOtp("0711000012", "203.0.113.10").statusCode()).isEqualTo(202);
        assertThat(requestOtp("0711000013", "203.0.113.10").statusCode()).isEqualTo(202);
        assertThat(requestOtp("0711000014", "203.0.113.10").statusCode()).isEqualTo(429);
    }

    @Test
    void enforcesOverallSpendCapAcrossPhonesAndAddresses() throws Exception {
        assertThat(requestOtp("0711000021", "192.0.2.1").statusCode()).isEqualTo(202);
        assertThat(requestOtp("0711000022", "192.0.2.2").statusCode()).isEqualTo(202);
        assertThat(requestOtp("0711000023", "192.0.2.3").statusCode()).isEqualTo(202);
        assertThat(requestOtp("0711000024", "192.0.2.4").statusCode()).isEqualTo(202);
        assertThat(requestOtp("0711000025", "192.0.2.5").statusCode()).isEqualTo(429);
    }

    private HttpResponse<String> requestOtp(String phone, String address) throws Exception {
        String json = objectMapper.writeValueAsString(Map.of("phone", phone));
        HttpRequest request = HttpRequest.newBuilder(URI.create("http://localhost:" + port + "/api/v1/identity/guest/otp"))
            .header("Content-Type", "application/json")
            .header("X-Forwarded-For", address)
            .POST(HttpRequest.BodyPublishers.ofString(json))
            .build();
        return client.send(request, HttpResponse.BodyHandlers.ofString());
    }
}
