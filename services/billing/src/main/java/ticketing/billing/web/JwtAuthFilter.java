package ticketing.billing.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import ticketing.billing.app.AuthPrincipal;
import ticketing.billing.app.TokenVerifier;
import ticketing.billing.config.BillingProperties;

@Component
public class JwtAuthFilter extends OncePerRequestFilter {
    private final TokenVerifier verifier;
    private final BillingProperties properties;

    public JwtAuthFilter(TokenVerifier verifier, BillingProperties properties) {
        this.verifier = verifier;
        this.properties = properties;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        if (properties.isAuthDisabled()) {
            var principal = new AuthPrincipal(
                "00000000-0000-4000-8000-000000000001",
                "session",
                UUID.fromString("00000000-0000-4000-8000-000000000001"),
                true,
                UUID.fromString("00000000-0000-4000-8000-000000000002")
            );
            SecurityContextHolder.getContext().setAuthentication(
                new UsernamePasswordAuthenticationToken(
                    principal,
                    null,
                    List.of(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_ADMIN"))
                )
            );
            chain.doFilter(request, response);
            return;
        }
        String header = request.getHeader("Authorization");
        if (header != null && (header.startsWith("Bearer ") || header.startsWith("bearer "))) {
            String token = header.substring(7).trim();
            if (!token.isEmpty()) {
                verifier.verify(token, Instant.now()).ifPresent(principal -> {
                    var authorities = principal.isAdmin()
                        ? List.of(new SimpleGrantedAuthority("ROLE_USER"), new SimpleGrantedAuthority("ROLE_ADMIN"))
                        : List.of(new SimpleGrantedAuthority("ROLE_USER"));
                    SecurityContextHolder.getContext().setAuthentication(
                        new UsernamePasswordAuthenticationToken(principal, null, authorities)
                    );
                });
            }
        }
        chain.doFilter(request, response);
    }
}
