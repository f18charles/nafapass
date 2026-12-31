package ticketing.identity.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import ticketing.identity.web.JwtAuthFilter;
import ticketing.identity.web.SecurityErrorWriter;

@Configuration
@EnableWebSecurity
public class SecurityConfig {
    @Bean
    public PasswordEncoder passwordEncoder(IdentityProperties properties) {
        return new BCryptPasswordEncoder(properties.getPassword().getBcryptStrength());
    }

    @Bean
    public org.springframework.security.core.userdetails.UserDetailsService userDetailsService() {
        return username -> {
            throw new org.springframework.security.core.userdetails.UsernameNotFoundException("use JWT authentication");
        };
    }

    @Bean
    public SecurityFilterChain securityFilterChain(
        HttpSecurity http,
        SecurityErrorWriter errorWriter,
        JwtAuthFilter jwtAuthFilter
    ) throws Exception {
        http
            .addFilterBefore(jwtAuthFilter, UsernamePasswordAuthenticationFilter.class)
            .csrf(csrf -> csrf.disable())
            .httpBasic(basic -> basic.disable())
            .formLogin(form -> form.disable())
            .logout(logout -> logout.disable())
            .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
            .authorizeHttpRequests(auth -> auth
                .requestMatchers(
                    "/health/**",
                    "/metrics",
                    "/internal/rpc/**",
                    "/api/v1/identity/health/**",
                    "/api/v1/identity/metrics",
                    "/api/v1/identity/internal/rpc/**",
                    "/api/v1/identity/register",
                    "/api/v1/identity/sign-in",
                    "/api/v1/identity/email/verify",
                    "/api/v1/identity/password-reset",
                    "/api/v1/identity/password-reset/confirm",
                    "/api/v1/identity/guest/otp",
                    "/api/v1/identity/guest/verify",
                    "/api/v1/identity/.well-known/jwks.json"
                ).permitAll()
                .anyRequest().authenticated()
            )
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((request, response, authException) ->
                    errorWriter.write(request, response, 401, "identity.unauthenticated", "authentication required"))
                .accessDeniedHandler((request, response, accessDeniedException) ->
                    errorWriter.write(request, response, 403, "identity.forbidden", "access denied"))
            );
        return http.build();
    }
}
