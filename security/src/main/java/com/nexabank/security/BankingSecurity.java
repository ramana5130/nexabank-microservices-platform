package com.nexabank.security;

import jakarta.servlet.DispatcherType;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.Collection;
import java.util.LinkedHashSet;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.HttpMethod;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.config.http.SessionCreationPolicy;
import org.springframework.security.core.GrantedAuthority;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.core.DelegatingOAuth2TokenValidator;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.jwt.JwtClaimValidator;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.security.oauth2.jwt.JwtValidators;
import org.springframework.security.oauth2.jwt.NimbusJwtDecoder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationConverter;
import org.springframework.security.oauth2.server.resource.authentication.JwtGrantedAuthoritiesConverter;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
public class BankingSecurity {
    @Bean
    CorrelationFilter correlationFilter() {
        return new CorrelationFilter();
    }

    @Bean
    CurrentUser currentUser(
            @Value("${spring.security.oauth2.resourceserver.jwt.audiences}") String audience) {
        return new CurrentUser(audience);
    }

    @Bean
    JwtDecoder decoder(
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String keys,
            @Value("${spring.security.oauth2.resourceserver.jwt.audiences}") String audience) {
        return forAudience(issuer, keys, audience);
    }

    public static JwtDecoder forAudience(String issuer, String keys, String audience) {
        NimbusJwtDecoder decoder = NimbusJwtDecoder.withJwkSetUri(keys).build();
        decoder.setJwtValidator(new DelegatingOAuth2TokenValidator<>(
                JwtValidators.createDefaultWithIssuer(issuer),
                new JwtClaimValidator<Collection<String>>("aud", values -> values != null && values.contains(audience)),
                new JwtClaimValidator<String>("sub", subject -> subject != null && !subject.isBlank()),
                new JwtClaimValidator<Object>("exp", expiry -> expiry != null)));
        return decoder;
    }

    @Bean
    SecurityFilterChain banking(HttpSecurity http, JwtDecoder decoder) throws Exception {
        return configure(http, decoder)
                .authorizeHttpRequests(auth -> auth
                        .dispatcherTypeMatchers(DispatcherType.ERROR).permitAll()
                        .requestMatchers(HttpMethod.GET, "/actuator/health").permitAll()
                        .requestMatchers(HttpMethod.POST, "/api/v1/customers")
                            .hasAnyRole("CUSTOMER", "BANK_TELLER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/customers/me").hasRole("CUSTOMER")
                        // Account opening relays the customer's token here for the KYC lookup.
                        .requestMatchers(HttpMethod.GET, "/api/v1/customers/{id}")
                            .hasAnyRole("CUSTOMER", "KYC_OFFICER", "BANK_TELLER", "BANK_MANAGER")
                        .requestMatchers(HttpMethod.PATCH, "/api/v1/customers/{id}/kyc")
                            .hasRole("KYC_OFFICER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/accounts", "/api/v1/transfers")
                            .hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.GET, "/api/v1/accounts", "/api/v1/accounts/{id}",
                                "/api/v1/transfers/{id}").hasRole("CUSTOMER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/accounts/{id}/deposits")
                            .hasRole("BANK_TELLER")
                        .requestMatchers(HttpMethod.POST, "/api/v1/accounts/{id}/freeze")
                            .hasRole("BANK_MANAGER")
                        .anyRequest().denyAll())
                .build();
    }

    public static HttpSecurity configure(HttpSecurity http, JwtDecoder decoder) throws Exception {
        var converter = new JwtAuthenticationConverter();
        converter.setJwtGrantedAuthoritiesConverter(BankingSecurity::authorities);
        return http
                .csrf(csrf -> csrf.disable())
                .sessionManagement(session -> session.sessionCreationPolicy(SessionCreationPolicy.STATELESS))
                .requestCache(cache -> cache.disable())
                .oauth2ResourceServer(oauth -> oauth
                        .jwt(jwt -> jwt.decoder(decoder).jwtAuthenticationConverter(converter))
                        .authenticationEntryPoint((request, response, error) -> {
                            response.setHeader("WWW-Authenticate", "Bearer");
                            problem(response, 401, "Unauthorized");
                        })
                        .accessDeniedHandler((request, response, error) -> problem(response, 403, "Forbidden")));
    }

    public static Collection<GrantedAuthority> authorities(Jwt jwt) {
        var result = new LinkedHashSet<>(new JwtGrantedAuthoritiesConverter().convert(jwt));
        if (jwt.getClaims().get("realm_access") instanceof Map<?, ?> realm
                && realm.get("roles") instanceof Collection<?> roles) {
            for (Object role : roles) {
                if (role instanceof String name && !name.isBlank()) {
                    result.add(new SimpleGrantedAuthority("ROLE_" + name));
                }
            }
        }
        return result;
    }

    private static void problem(HttpServletResponse response, int status, String title) throws IOException {
        response.setStatus(status);
        response.setContentType("application/problem+json");
        response.getWriter().write("{\"title\":\"" + title + "\",\"status\":" + status + "}");
    }
}
