package com.nexabank.account.client;

import com.nexabank.account.common.BusinessException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Resolves ownership and KYC using the authenticated caller's token.
 * Uses the gateway's public customer route by default.
 */
@Component
public class CustomerClient {

    private final RestClient client;

    public CustomerClient(@Value("${clients.customer.base-url}") String baseUrl,
            @Value("${clients.customer.timeout}") Duration timeout) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        this.client = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory).build();
    }

    public CustomerSnapshot getCurrentCustomer() {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwt) || !jwt.isAuthenticated()) {
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "Authenticated customer required");
        }
        try {
            CustomerSnapshot snapshot = client.get().uri("/api/v1/customers/me")
                    .headers(headers -> headers.setBearerAuth(jwt.getToken().getTokenValue()))
                    .retrieve().body(CustomerSnapshot.class);
            if (snapshot == null || snapshot.customerId() == null
                    || snapshot.kycStatus() == null || snapshot.kycStatus().isBlank()) {
                throw new BusinessException(HttpStatus.BAD_GATEWAY, "Incomplete customer identity");
            }
            return snapshot;
        } catch (HttpClientErrorException.Unauthorized ex) {
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "Customer authentication required");
        } catch (HttpClientErrorException.Forbidden ex) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "Customer access denied");
        } catch (HttpClientErrorException.NotFound ex) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "Customer not found");
        } catch (RestClientException ex) {
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "Customer service is unavailable");
        }
    }

    public record CustomerSnapshot(UUID customerId, String kycStatus) {
    }
}
