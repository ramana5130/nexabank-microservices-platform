package com.nexabank.transaction.client;

import com.nexabank.security.DownstreamHttp;
import java.time.Duration;
import java.time.Instant;
import org.springframework.http.converter.FormHttpMessageConverter;
import org.springframework.security.oauth2.client.http.OAuth2ErrorResponseErrorHandler;
import org.springframework.security.oauth2.core.http.converter.OAuth2AccessTokenResponseHttpMessageConverter;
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
            @Value("${TRANSACTION_CLIENT_SECRET}") String secret,
            @Value("${clients.posting-token.timeout}") Duration timeout) {
        client.setRestClient(DownstreamHttp.builder("posting-token", timeout)
                .configureMessageConverters(converters -> {
                    converters.addCustomConverter(new FormHttpMessageConverter());
                    converters.addCustomConverter(new OAuth2AccessTokenResponseHttpMessageConverter());
                })
                .defaultStatusHandler(new OAuth2ErrorResponseErrorHandler()).build());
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
