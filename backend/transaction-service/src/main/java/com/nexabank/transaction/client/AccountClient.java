package com.nexabank.transaction.client;

import java.math.BigDecimal;
import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.client.support.RestClientAdapter;
import org.springframework.web.service.annotation.PostExchange;
import org.springframework.web.service.invoker.HttpServiceProxyFactory;

/**
 * Synchronous call to Account Service's internal posting endpoint.
 * Outcomes are split in two so the caller can decide what is safe:
 * <ul>
 *   <li>{@link PostingRejectedException}: Account Service definitively refused the business request.</li>
 *   <li>{@link PostingUnavailableException}: outcome unknown (timeout, 5xx, 409 conflict). Retrying is safe because
 *       Account Service applies each reference at most once.</li>
 * </ul>
 */
@Component
public class AccountClient {

    interface AccountApi {
        @PostExchange("/internal/v1/accounts/transfers")
        void postTransfer(@RequestBody PostingRequest body);
    }

    private final AccountApi client;
    private final PostingTokenProvider tokens;

    public AccountClient(@Value("${clients.account.base-url}") String baseUrl,
            @Value("${clients.account.timeout}") Duration timeout, PostingTokenProvider tokens) {
        this.tokens = tokens;
        HttpClient httpClient = HttpClient.newBuilder().connectTimeout(timeout).build();
        JdkClientHttpRequestFactory requestFactory = new JdkClientHttpRequestFactory(httpClient);
        requestFactory.setReadTimeout(timeout);
        RestClient rest = RestClient.builder().baseUrl(baseUrl).requestFactory(requestFactory)
                .requestInitializer(request -> request.getHeaders().setBearerAuth(tokens.token())).build();
        this.client = HttpServiceProxyFactory.builderFor(RestClientAdapter.create(rest))
                .build().createClient(AccountApi.class);
    }

    public void postTransfer(UUID reference, UUID initiatingCustomerId, UUID sourceAccountId, UUID targetAccountId, BigDecimal amount,
            String currency) {
        PostingRequest body = new PostingRequest(reference, initiatingCustomerId, sourceAccountId, targetAccountId, amount, currency);
        try {
            client.postTransfer(body);
        } catch (HttpClientErrorException ex) {
            if (ex.getStatusCode().value() == 401 || ex.getStatusCode().value() == 403) {
                tokens.invalidate();
                throw new PostingUnavailableException("Posting authentication refused", ex);
            }
            if (ex.getStatusCode().value() == 409) {
                throw new PostingUnavailableException("Account service reported a concurrent update", ex);
            }
            throw new PostingRejectedException(extractDetail(ex));
        } catch (RestClientException ex) {
            throw new PostingUnavailableException("Account service did not respond in time", ex);
        }
    }

    @SuppressWarnings("unchecked")
    private static String extractDetail(HttpClientErrorException ex) {
        try {
            Map<String, Object> problem = ex.getResponseBodyAs(Map.class);
            if (problem != null && problem.get("detail") != null) {
                return String.valueOf(problem.get("detail"));
            }
        } catch (RuntimeException ignored) {
            // fall through to the generic reason
        }
        return "Rejected by account service (HTTP " + ex.getStatusCode().value() + ")";
    }

    public record PostingRequest(UUID reference, UUID initiatingCustomerId, UUID sourceAccountId, UUID targetAccountId, BigDecimal amount,
            String currency) {
    }

    public static class PostingRejectedException extends RuntimeException {
        public PostingRejectedException(String message) {
            super(message);
        }
    }

    public static class PostingUnavailableException extends RuntimeException {
        public PostingUnavailableException(String message, Throwable cause) {
            super(message, cause);
        }
    }
}
