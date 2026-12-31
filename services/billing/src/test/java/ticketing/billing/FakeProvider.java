package ticketing.billing;

import java.net.ServerSocket;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.file.Path;
import java.time.Duration;

public final class FakeProvider {
    public static final String SECRET = "test-secret";
    private static FakeProvider instance;

    private final int port;
    private final Process process;

    private FakeProvider() {
        try {
            int chosen;
            try (ServerSocket socket = new ServerSocket(0)) {
                chosen = socket.getLocalPort();
            }
            Path tools = Path.of("..", "..", "tools").toAbsolutePath().normalize();
            ProcessBuilder builder = new ProcessBuilder(
                pythonCommand(), "-m", "fake_payment_provider",
                "--port", String.valueOf(chosen),
                "--secret", SECRET,
                "--callback-url", "http://localhost:1/api/v1/billing/callbacks/fake"
            );
            builder.directory(tools.toFile());
            builder.redirectErrorStream(true);
            this.process = builder.start();
            this.port = chosen;
            waitForHealth();
            Runtime.getRuntime().addShutdownHook(new Thread(() -> process.destroy()));
        } catch (Exception e) {
            throw new IllegalStateException("could not start fake payment provider", e);
        }
    }

    public static synchronized FakeProvider get() {
        if (instance == null) {
            instance = new FakeProvider();
        }
        return instance;
    }

    public String baseUrl() {
        return "http://localhost:" + port;
    }

    private static String pythonCommand() {
        String configured = System.getenv("PYTHON");
        if (configured != null && !configured.isBlank()) {
            return configured;
        }
        try {
            Process probe = new ProcessBuilder("python3", "--version").redirectErrorStream(true).start();
            if (probe.waitFor() == 0) {
                return "python3";
            }
        } catch (Exception ignored) {
            // fall back to python
        }
        return "python";
    }

    private void waitForHealth() throws Exception {
        HttpClient client = HttpClient.newHttpClient();
        URI uri = URI.create(baseUrl() + "/health");
        for (int i = 0; i < 50; i++) {
            try {
                HttpResponse<String> response = client.send(
                    HttpRequest.newBuilder(uri).timeout(Duration.ofMillis(500)).GET().build(),
                    HttpResponse.BodyHandlers.ofString()
                );
                if (response.statusCode() == 200) {
                    return;
                }
            } catch (Exception ignored) {
                // retry
            }
            Thread.sleep(100);
        }
        throw new IllegalStateException("fake payment provider did not become healthy");
    }
}
