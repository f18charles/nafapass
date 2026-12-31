package ticketing.billing.web;

import java.time.Instant;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.app.HandleCallback;

@RestController
@RequestMapping("/api/v1/billing/callbacks")
public class CallbackController {
    private final HandleCallback handleCallback;

    public CallbackController(HandleCallback handleCallback) {
        this.handleCallback = handleCallback;
    }

    @PostMapping("/{provider}")
    public ResponseEntity<Void> callback(
        @PathVariable("provider") String provider,
        @RequestHeader(value = "X-Fake-Signature", required = false) String signature,
        @RequestBody String rawBody
    ) {
        handleCallback.handle(provider, rawBody, signature, Instant.now());
        return ResponseEntity.ok().build();
    }
}
