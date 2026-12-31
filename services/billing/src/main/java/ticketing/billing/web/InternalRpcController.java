package ticketing.billing.web;

import java.util.UUID;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ticketing.billing.app.DepositCheckResponse;
import ticketing.billing.app.DepositService;

@RestController
public class InternalRpcController {
    private final DepositService deposits;

    public InternalRpcController(DepositService deposits) {
        this.deposits = deposits;
    }

    @PostMapping({"/internal/rpc/check-deposit-cleared", "/api/v1/billing/internal/rpc/check-deposit-cleared"})
    public DepositCheckResponse checkDepositCleared(@RequestBody DepositCheckRequest request) {
        UUID eventId;
        try {
            eventId = UUID.fromString(request.event_id());
        } catch (Exception e) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST, "billing.invalid_request", "invalid event_id");
        }
        return deposits.checkCleared(eventId);
    }

    public record DepositCheckRequest(String event_id, String request_id) {}
}
