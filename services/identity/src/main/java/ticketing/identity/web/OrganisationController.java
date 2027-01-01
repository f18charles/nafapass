package ticketing.identity.web;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import java.util.List;
import java.util.Map;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;
import ticketing.identity.app.AuthPrincipal;
import ticketing.identity.app.ManageOrganisations;
import ticketing.identity.domain.Organisation;

@RestController
@RequestMapping("/api/v1/identity")
public class OrganisationController {
    private final ManageOrganisations manage;

    public OrganisationController(ManageOrganisations manage) {
        this.manage = manage;
    }

    @PostMapping("/organisations")
    public ResponseEntity<OrganisationResponse> create(
        @AuthenticationPrincipal AuthPrincipal principal,
        @Valid @RequestBody CreateOrganisationRequest request
    ) {
        Organisation org = manage.createOrganisation(principal, request.name());
        return ResponseEntity.status(HttpStatus.CREATED).body(OrganisationResponse.from(org));
    }

    @GetMapping("/organisations")
    public Map<String, Object> list(@AuthenticationPrincipal AuthPrincipal principal) {
        List<OrganisationResponse> items = manage.listOrganisations(principal).stream()
            .map(OrganisationResponse::from)
            .toList();
        return Map.of("items", items);
    }

    @GetMapping("/admin/organisers")
    public Map<String, Object> pendingOrganisers(
        @AuthenticationPrincipal AuthPrincipal principal,
        @RequestParam(value = "status", required = false, defaultValue = "pending") String status
    ) {
        List<OrganisationResponse> items = manage.listOrganisersByStatus(principal, status).stream()
            .map(OrganisationResponse::from)
            .toList();
        return Map.of("items", items);
    }

    @PostMapping("/admin/organisers/approve")
    public ResponseEntity<Void> decide(
        @AuthenticationPrincipal AuthPrincipal principal,
        @Valid @RequestBody AdminDecisionRequest request
    ) {
        manage.decideOrganiser(principal, request.org_id(), request.decision());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/organisations/{org_id}/members")
    public ResponseEntity<Void> addMember(
        @AuthenticationPrincipal AuthPrincipal principal,
        @PathVariable("org_id") String orgId,
        @Valid @RequestBody AddMemberRequest request
    ) {
        manage.addMember(principal, orgId, request.user_id(), request.role());
        return ResponseEntity.status(HttpStatus.CREATED).build();
    }

    @DeleteMapping("/organisations/{org_id}/members")
    public ResponseEntity<Void> removeMember(
        @AuthenticationPrincipal AuthPrincipal principal,
        @PathVariable("org_id") String orgId,
        @Valid @RequestBody RemoveMemberRequest request
    ) {
        manage.removeMember(principal, orgId, request.user_id());
        return ResponseEntity.noContent().build();
    }

    public record CreateOrganisationRequest(@NotBlank String name) {}
    public record AdminDecisionRequest(@NotBlank String org_id, @NotBlank String decision) {}
    public record AddMemberRequest(@NotBlank String user_id, @NotBlank String role) {}
    public record RemoveMemberRequest(@NotBlank String user_id) {}
    public record OrganisationResponse(String org_id, String name, String status, java.time.Instant created_at) {
        static OrganisationResponse from(Organisation org) {
            return new OrganisationResponse(
                org.getId().toString(), org.getName(), org.getStatus().name(), org.getCreatedAt());
        }
    }
}
