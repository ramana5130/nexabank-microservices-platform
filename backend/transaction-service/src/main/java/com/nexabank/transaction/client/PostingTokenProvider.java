package com.nexabank.transaction.client;

import java.time.Instant;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.security.oauth2.client.endpoint.OAuth2ClientCredentialsGrantRequest;
import org.springframework.security.oauth2.client.endpoint.RestClientClientCredentialsTokenResponseClient;
import org.springframework.security.oauth2.client.registration.ClientRegistration;
import org.springframework.security.oauth2.core.AuthorizationGrantType;
import org.springframework.security.oauth2.core.OAuth2AccessToken;
import org.springframework.security.oauth2.core.OAuth2AuthorizationException;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClientException;

@Component
class PostingTokenProvider {
    private final RestClientClientCredentialsTokenResponseClient client = new RestClientClientCredentialsTokenResponseClient();
    private final OAuth2ClientCredentialsGrantRequest grant;
    private OAuth2AccessToken cached;

    PostingTokenProvider(@Value("${spring.security.oauth2.resourceserver.jwt.issuer-uri}") String issuer,
            @Value("${TRANSACTION_CLIENT_SECRET}") String secret) {
        var registration = ClientRegistration.withRegistrationId("posting")
                .clientId("transaction-service").clientSecret(secret)
                .authorizationGrantType(AuthorizationGrantType.CLIENT_CREDENTIALS)
                .tokenUri(issuer + "/protocol/openid-connect/token").build();
        grant = new OAuth2ClientCredentialsGrantRequest(registration);
    }

    synchronized String token() {
        if (cached == null || cached.getExpiresAt() == null || !cached.getExpiresAt().isAfter(Instant.now().plusSeconds(30))) {
            try {
                cached = client.getTokenResponse(grant).getAccessToken();
            } catch (OAuth2AuthorizationException | RestClientException ex) {
                throw new AccountClient.PostingUnavailableException("Posting authentication unavailable", ex);
            }
        }
        return cached.getTokenValue();
    }

    synchronized void invalidate() {
        cached = null;
    }
}
