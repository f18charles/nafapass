package ticketing.billing.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.annotation.web.configuration.EnableWebSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.web.SecurityFilterChain;
import org.springframework.security.web.authentication.UsernamePasswordAuthenticationFilter;
import ticketing.billing.web.JwtAuthFilter;
import ticketing.billing.web.SecurityErrorWriter;

@Configuration
@EnableWebSecurity
public class SecurityConfig {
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
                    "/api/v1/billing/health/**",
                    "/api/v1/billing/metrics",
                    "/api/v1/billing/callbacks/**",
                    "/api/v1/billing/payment-providers",
                    "/internal/rpc/**",
                    "/api/v1/billing/invoices/**"
                ).permitAll()
                .requestMatchers(
                    "/api/v1/billing/payments/**",
                    "/api/v1/billing/deposits/**",
                    "/api/v1/billing/refunds/**",
                    "/api/v1/billing/payouts/**"
                ).authenticated()
                .anyRequest().authenticated()
            )
            .exceptionHandling(ex -> ex
                .authenticationEntryPoint((request, response, authException) ->
                    errorWriter.write(request, response, 401, "billing.unauthenticated", "authentication required"))
                .accessDeniedHandler((request, response, accessDeniedException) ->
                    errorWriter.write(request, response, 403, "billing.forbidden", "access denied"))
            );
        return http.build();
    }
}
