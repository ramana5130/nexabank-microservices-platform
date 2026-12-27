package com.nexabank.security;

import static org.junit.jupiter.api.Assertions.*;

import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class CurrentUserTest {
    private static final String API = "nexabank-api";
    private static final String ISSUER = "https://example.org/realms/nexabank";
    private final CurrentUser current = new CurrentUser(API);

    @AfterEach
    void clear() {
        SecurityContextHolder.clearContext();
    }

    @Test
    void readsEachRequestWithoutCachingThePreviousCustomer() {
        login(ISSUER, "Asha-01", API);
        assertEquals(new AuthenticatedIdentity(ISSUER, "Asha-01"), current.identity());
        assertTrue(current.hasRole("CUSTOMER"));
        assertFalse(current.hasRole("BANK_TELLER"));
        assertFalse(current.hasRole("ADMIN")); // scope is not a role
        login(ISSUER, "ram", API);
        assertEquals(new AuthenticatedIdentity(ISSUER, "ram"), current.identity());
    }

    @Test
    void identityIncludesIssuerAndPreservesCase() {
        var asha = new AuthenticatedIdentity(ISSUER, "Asha");
        assertNotEquals(asha, new AuthenticatedIdentity(ISSUER, "asha"));
        assertNotEquals(asha, new AuthenticatedIdentity(ISSUER + "-other", "Asha"));
    }

    @Test
    void rejectsMissingNonJwtAndUnauthenticatedCallers() {
        denied();
        SecurityContextHolder.getContext().setAuthentication(
                UsernamePasswordAuthenticationToken.authenticated("asha", null, List.of()));
        denied();
        login(ISSUER, "asha", API);
        SecurityContextHolder.getContext().getAuthentication().setAuthenticated(false);
        denied();
    }

    @Test
    void rejectsIncompleteIdentities() {
        login(null, "asha", API);
        denied();
        login(ISSUER, null, API);
        denied();
        login(ISSUER, " ", API);
        denied();
    }

    @Test
    void rejectsPostingTokensEvenWithCustomerAuthorities() {
        login(ISSUER, "service", "account-posting");
        denied();
        login(ISSUER, "service", API, "account-posting");
        denied();
        login(ISSUER, "service", "other");
        denied();
    }

    private void denied() {
        assertThrows(AccessDeniedException.class, current::identity);
        assertThrows(AccessDeniedException.class, () -> current.hasRole("CUSTOMER"));
    }

    private void login(String issuer, String subject, String... audiences) {
        var builder = Jwt.withTokenValue("test").header("alg", "RS256")
                .audience(List.of(audiences)).claim("scope", "ADMIN")
                .claim("realm_access", Map.of("roles", List.of("CUSTOMER")));
        if (issuer != null) builder.issuer(issuer);
        if (subject != null) builder.subject(subject);
        var jwt = builder.build();
        SecurityContextHolder.getContext().setAuthentication(
                new JwtAuthenticationToken(jwt, BankingSecurity.authorities(jwt)));
    }
}
