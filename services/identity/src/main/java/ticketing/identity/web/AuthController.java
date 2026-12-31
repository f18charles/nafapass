package ticketing.identity.web;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Email;
import jakarta.validation.constraints.NotBlank;
import java.time.format.DateTimeFormatter;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import ticketing.identity.app.RegisterUser;
import ticketing.identity.app.ResetPassword;
import ticketing.identity.app.SignIn;
import ticketing.identity.app.TokenService;

@RestController
@RequestMapping("/api/v1/identity")
public class AuthController {
    private final RegisterUser registerUser;
    private final SignIn signIn;
    private final ResetPassword resetPassword;
    private final TokenService tokens;

    public AuthController(RegisterUser registerUser, SignIn signIn, ResetPassword resetPassword, TokenService tokens) {
        this.registerUser = registerUser;
        this.signIn = signIn;
        this.resetPassword = resetPassword;
        this.tokens = tokens;
    }

    @PostMapping("/register")
    public ResponseEntity<RegisterResponse> register(@Valid @RequestBody RegisterRequest request, HttpServletRequest http) {
        UUID userId = registerUser.register(request.email(), request.password(), request.phone(), RequestIds.from(http));
        return ResponseEntity.status(HttpStatus.CREATED).body(new RegisterResponse(userId.toString(), true));
    }

    @PostMapping("/email/verify")
    public ResponseEntity<Void> verifyEmail(@Valid @RequestBody TokenRequest request) {
        registerUser.verifyEmail(request.token());
        return ResponseEntity.noContent().build();
    }

    @PostMapping("/sign-in")
    public SignInResponse signIn(@Valid @RequestBody SignInRequest request) {
        TokenService.IssuedToken issued = signIn.signIn(request.email(), request.password(), request.org_id());
        return new SignInResponse(issued.token(), DateTimeFormatter.ISO_INSTANT.format(issued.expiresAt()));
    }

    @PostMapping("/password-reset")
    public ResponseEntity<Void> requestReset(@Valid @RequestBody EmailRequest request, HttpServletRequest http) {
        resetPassword.requestReset(request.email(), RequestIds.from(http));
        return ResponseEntity.accepted().build();
    }

    @PostMapping("/password-reset/confirm")
    public ResponseEntity<Void> confirmReset(@Valid @RequestBody ResetConfirmRequest request) {
        resetPassword.confirmReset(request.token(), request.new_password());
        return ResponseEntity.noContent().build();
    }

    @GetMapping("/.well-known/jwks.json")
    public Map<String, Object> jwks() {
        return tokens.jwks();
    }

    public record RegisterRequest(@NotBlank @Email String email, @NotBlank String password, String phone) {}
    public record RegisterResponse(String user_id, boolean verification_sent) {}
    public record TokenRequest(@NotBlank String token) {}
    public record EmailRequest(@NotBlank @Email String email) {}
    public record SignInRequest(@NotBlank @Email String email, @NotBlank String password, String org_id) {}
    public record SignInResponse(String session_token, String expires_at) {}
    public record ResetConfirmRequest(@NotBlank String token, @NotBlank String new_password) {}
}
