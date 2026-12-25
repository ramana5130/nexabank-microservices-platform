package com.nexabank.account.client;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.nexabank.account.common.BusinessException;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;
import org.springframework.web.service.annotation.GetExchange;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * Synchronous dependency on Customer Service (KYC check at account opening).
 * Uses the gateway's public customer route by default.
 */
@Component
public class CustomerClient {

    interface CustomerApi {
        @GetExchange("/api/v1/customers/{id}")
        CustomerSnapshot getCustomer(@PathVariable("id") UUID id);
    }

    private final CustomerApi client;

    public CustomerClient(@Value("${clients.customer.base-url}") String baseUrl,
            @Value("${clients.customer.timeout}") Duration timeout) {
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        RestClient rest = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory)
                .requestInitializer(request -> {
                    // This synchronous KYC request re-enters the authenticated gateway.
                    if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes current) {
                        String auth = current.getRequest().getHeader("Authorization");
                        if (auth != null && auth.startsWith("Bearer ")) {
                            request.getHeaders().set("Authorization", auth);
                        }
                    }
                }).build();
        this.client = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(rest))
                .build().createClient(CustomerApi.class);
    }

    public CustomerSnapshot getCustomer(UUID customerId) {
        try {
            CustomerSnapshot snapshot = client.getCustomer(customerId);
            if (snapshot == null) {
                throw new BusinessException(HttpStatus.BAD_GATEWAY, "Customer service returned an empty response");
            }
            return snapshot;
        } catch (HttpClientErrorException.NotFound ex) {
            throw new BusinessException(HttpStatus.NOT_FOUND, "Customer not found");
        } catch (RestClientException ex) {
            throw new BusinessException(HttpStatus.SERVICE_UNAVAILABLE, "Customer service is unavailable");
        }
    }

    /** Only the fields this service needs; the rest of the customer record stays private to Customer Service. */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record CustomerSnapshot(UUID id, String kycStatus) {
    }
}
