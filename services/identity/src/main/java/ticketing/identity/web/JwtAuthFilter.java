package ticketing.identity.web;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.time.Instant;
import java.util.List;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;
import ticketing.identity.app.AuthPrincipal;
import ticketing.identity.app.TokenService;

@Component
public class JwtAuthFilter extends OncePerRequestFilter {
    private final TokenService tokens;

    public JwtAuthFilter(TokenService tokens) {
        this.tokens = tokens;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
        throws ServletException, IOException {
        String header = request.getHeader("Authorization");
        if (header != null && (header.startsWith("Bearer ") || header.startsWith("bearer "))) {
            String token = header.substring(7).trim();
            if (!token.isEmpty()) {
                try {
                    TokenService.ParsedToken parsed = tokens.verify(token, Instant.now());
                    AuthPrincipal principal = new AuthPrincipal(
                        parsed.subject(), parsed.kind(), parsed.userId(), parsed.orgId(), parsed.phone(), parsed.admin());
                    String role = principal.isGuest() ? "ROLE_GUEST" : "ROLE_USER";
                    List<SimpleGrantedAuthority> authorities = principal.isAdmin()
                        ? List.of(new SimpleGrantedAuthority(role), new SimpleGrantedAuthority("ROLE_ADMIN"))
                        : List.of(new SimpleGrantedAuthority(role));
                    var authentication = new UsernamePasswordAuthenticationToken(
                        principal, null, authorities);
                    SecurityContextHolder.getContext().setAuthentication(authentication);
                } catch (IllegalArgumentException ignored) {
                    SecurityContextHolder.clearContext();
                }
            }
        }
        chain.doFilter(request, response);
    }
}
