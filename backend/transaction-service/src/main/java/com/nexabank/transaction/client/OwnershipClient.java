package com.nexabank.transaction.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.nexabank.transaction.common.BusinessException;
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

/** User-token lookups only. Internal postings use AccountClient's separate service token. */
@Component
public class OwnershipClient {
    private final RestClient gateway;

    public OwnershipClient(@Value("${clients.ownership.base-url}") String baseUrl,
            @Value("${clients.ownership.timeout}") Duration timeout) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder().connectTimeout(timeout).build());
        factory.setReadTimeout(timeout);
        gateway = RestClient.builder().baseUrl(baseUrl).requestFactory(factory).build();
    }

    public UUID currentCustomerId() {
        return lookup("/api/v1/customers/me").customerId();
    }

    public UUID requireOwnedSource(UUID sourceId) {
        UUID customerId = currentCustomerId();
        Ownership source = lookup("/api/v1/accounts/" + sourceId);
        if (!sourceId.equals(source.id()) || !customerId.equals(source.customerId())) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "Account not found");
        }
        return customerId;
    }

    private Ownership lookup(String path) {
        var authentication = SecurityContextHolder.getContext().getAuthentication();
        if (!(authentication instanceof JwtAuthenticationToken jwt) || !jwt.isAuthenticated()) {
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "Authenticated customer required");
        }
        try {
            var result = gateway.get().uri(path)
                    .headers(headers -> headers.setBearerAuth(jwt.getToken().getTokenValue()))
                    .retrieve().body(Ownership.class);
            if (result == null || result.customerId() == null) {
                throw new BusinessException(HttpStatus.BAD_GATEWAY, "Incomplete ownership response");
            }
            return result;
        } catch (HttpClientErrorException.NotFound ex) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "Resource not found");
        } catch (HttpClientErrorException.Unauthorized ex) {
            throw new BusinessException(HttpStatus.UNAUTHORIZED, "Customer authentication required");
        } catch (HttpClientErrorException.Forbidden ex) {
            throw new BusinessException(HttpStatus.FORBIDDEN, "Customer access denied");
        } catch (RestClientException ex) {
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "Ownership lookup unavailable");
        }
    }

    @JsonIgnoreProperties(ignoreUnknown = true)
    private record Ownership(UUID id, UUID customerId) {}
}
