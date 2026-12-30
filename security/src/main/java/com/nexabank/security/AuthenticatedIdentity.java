package com.nexabank.security;

/** Exact OpenID Connect identity key for customer lookup. Subjects are opaque strings. */
public record AuthenticatedIdentity(String issuer, String subject) {
    public AuthenticatedIdentity {
        if (issuer == null || issuer.isBlank() || subject == null || subject.isBlank()) {
            throw new IllegalArgumentException("Issuer and subject are required");
        }
    }
}
