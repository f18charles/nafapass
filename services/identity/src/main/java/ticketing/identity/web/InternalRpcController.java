package ticketing.identity.web;

import java.util.Map;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;
import ticketing.identity.app.VerificationRpcService;

@RestController
public class InternalRpcController {
    private final VerificationRpcService rpc;

    public InternalRpcController(VerificationRpcService rpc) {
        this.rpc = rpc;
    }

    @PostMapping({
        "/internal/rpc/check-organiser-approval",
        "/api/v1/identity/internal/rpc/check-organiser-approval"
    })
    public Map<String, Object> checkOrganiserApproval(@RequestBody OrganiserApprovalRequest request) {
        if (request == null || request.org_id() == null) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                "identity.invalid_request", "org_id is required");
        }
        return rpc.checkOrganiserApproval(request.org_id());
    }

    @PostMapping({
        "/internal/rpc/verify-staff",
        "/api/v1/identity/internal/rpc/verify-staff"
    })
    public Map<String, Object> verifyStaff(@RequestBody StaffVerificationRequest request) {
        if (request == null || request.user_id() == null || request.org_id() == null) {
            throw new ApiException(org.springframework.http.HttpStatus.BAD_REQUEST,
                "identity.invalid_request", "user_id and org_id are required");
        }
        return rpc.verifyStaff(request.user_id(), request.org_id());
    }

    public record OrganiserApprovalRequest(String org_id, String request_id) {}
    public record StaffVerificationRequest(String user_id, String org_id, String request_id) {}
}
