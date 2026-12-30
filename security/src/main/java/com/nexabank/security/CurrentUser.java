package com.nexabank.security;

import org.springframework.security.access.AccessDeniedException;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

/** Reads the current API caller after Spring Security has verified the JWT. */
public final class CurrentUser {
    private final String audience;

    CurrentUser(String audience) {
        this.audience = audience;
    }

    public AuthenticatedIdentity identity() {
        var jwt = caller().getToken();
        return new AuthenticatedIdentity(jwt.getClaimAsString("iss"), jwt.getSubject());
    }

    public boolean hasRole(String role) {
        String expected = "ROLE_" + role;
        return caller().getAuthorities().stream()
                .anyMatch(authority -> expected.equals(authority.getAuthority()));
    }

    private JwtAuthenticationToken caller() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken auth) || !auth.isAuthenticated()) {
            throw new AccessDeniedException("Authenticated API user required");
        }
        var jwt = auth.getToken();
        var audiences = jwt.getAudience();
        if (audiences == null || !audiences.contains(audience) || audiences.contains("account-posting")) {
            throw new AccessDeniedException("API user token required");
        }
        var issuer = jwt.getClaimAsString("iss");
        var subject = jwt.getSubject();
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
            throw new AccessDeniedException("Missing caller identity");
        }
        return auth;
    }
}
