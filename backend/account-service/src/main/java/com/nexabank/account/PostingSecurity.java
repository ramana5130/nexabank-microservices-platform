package com.nexabank.account;

import com.nexabank.security.BankingSecurity;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpMethod;
import org.springframework.security.authorization.AuthorizationDecision;
import org.springframework.security.config.annotation.web.builders.HttpSecurity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.SecurityFilterChain;

@Configuration
class PostingSecurity {
    @Bean
    @Order(1)
    SecurityFilterChain internal(HttpSecurity http,
            @Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
            @Value("${spring.security.oauth2.resourceserver.jwt.jwk-set-uri}") String keys) throws Exception {
        var decoder = BankingSecurity.forAudience(issuer, keys, "account-posting");
        return BankingSecurity.configure(http.securityMatcher("/internal/**"), decoder)
                .authorizeHttpRequests(auth -> auth
                        .requestMatchers(HttpMethod.POST, "/internal/v1/accounts/transfers")
                        .access((principal, context) -> new AuthorizationDecision(
                                principal.get() instanceof JwtAuthenticationToken jwt &&
                                "transaction-service".equals(jwt.getToken().getClaimAsString("azp"))))
                        .anyRequest().denyAll())
                .build();
    }
}
