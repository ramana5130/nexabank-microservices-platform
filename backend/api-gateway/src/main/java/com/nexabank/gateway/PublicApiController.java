package com.nexabank.gateway;

import com.nexabank.security.DownstreamHttp;
import jakarta.servlet.http.HttpServletRequest;
import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.List;
import java.util.Map;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class PublicApiController {
    private static final int MAX_BODY = 64 * 1024;
    private final HttpClient client;
    private final Map<String, Duration> timeouts;
    private final Map<String, String> origins;

    PublicApiController(@Value("${routes.customers}") String customers,
            @Value("${routes.accounts}") String accounts, @Value("${routes.transfers}") String transfers,
            @Value("${gateway.timeouts.connect}") Duration connect,
            @Value("${gateway.timeouts.customers}") Duration customerTimeout,
            @Value("${gateway.timeouts.accounts}") Duration accountTimeout,
            @Value("${gateway.timeouts.transfers}") Duration transferTimeout) {
        client = HttpClient.newBuilder().connectTimeout(connect).build();
        timeouts = Map.of("customers", customerTimeout, "accounts", accountTimeout, "transfers", transferTimeout);
        if (timeouts.values().stream().anyMatch(t -> t.isZero() || t.isNegative())) {
            throw new IllegalArgumentException("Gateway route timeouts must be positive");
        }
        origins = Map.of("customers", customers, "accounts", accounts, "transfers", transfers);
    }

    @RequestMapping("/api/v1/**")
    ResponseEntity<?> forward(HttpServletRequest request) throws IOException {
        String path = request.getRequestURI();
        // Only accept literal public paths. Reject dot segments, encoded separators and matrix parameters.
        if (!path.matches("/api/v1/(customers|accounts|transfers)(/[a-zA-Z0-9-]+)*")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        String route = path.split("/")[3];
        String origin = origins.get(route);
        String query = request.getQueryString();
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        }
        HttpRequest.Builder outbound = HttpRequest.newBuilder(URI.create(origin + path + (query == null ? "" : "?" + query)))
                .timeout(timeouts.get(route))
                .method(request.getMethod(), HttpRequest.BodyPublishers.ofByteArray(body));
        if (DownstreamHttp.correlationId() != null) {
            outbound.header(DownstreamHttp.HEADER, DownstreamHttp.correlationId());
        }
        if (request.getUserPrincipal() instanceof JwtAuthenticationToken auth) {
            outbound.header("Authorization", "Bearer " + auth.getToken().getTokenValue());
        }
        for (String name : List.of("Content-Type", "Accept", "Idempotency-Key")) {
            if (request.getHeader(name) != null) {
                outbound.header(name, request.getHeader(name));
            }
        }
        long start = System.nanoTime();
        try {
            HttpResponse<byte[]> response = client.send(outbound.build(), HttpResponse.BodyHandlers.ofByteArray());
            DownstreamHttp.success(route, start, response.statusCode());
            var result = ResponseEntity.status(response.statusCode());
            for (String name : List.of("Content-Type", "Retry-After", "Allow", "WWW-Authenticate")) {
                response.headers().firstValue(name).ifPresent(value -> result.header(name, value));
            }
            // Created resources should be fetched through the same gateway.
            response.headers().firstValue("Location").map(URI::create)
                    .ifPresent(location -> result.location(URI.create(location.getRawPath())));
            return result.body(response.body());
        } catch (HttpTimeoutException ex) {
            DownstreamHttp.failure(route, start, ex);
            return problem(HttpStatus.GATEWAY_TIMEOUT, "Service timed out", request);
        } catch (IOException ex) {
            DownstreamHttp.failure(route, start, ex);
            return problem(HttpStatus.BAD_GATEWAY, "Service unavailable", request);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            DownstreamHttp.failure(route, start, ex);
            return problem(HttpStatus.SERVICE_UNAVAILABLE, "Request interrupted", request);
        }
    }

    private static ResponseEntity<ProblemDetail> problem(HttpStatus status, String detail, HttpServletRequest request) {
        if ("POST".equals(request.getMethod()) && "/api/v1/transfers".equals(request.getRequestURI())) {
            detail += ". Transfer outcome unknown. Retry with the same Idempotency-Key and request body.";
        }
        return ResponseEntity.of(ProblemDetail.forStatusAndDetail(status, detail)).build();
    }
}
