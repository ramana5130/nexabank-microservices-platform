package com.nexabank.gateway;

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
import org.springframework.http.ResponseEntity;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.server.ResponseStatusException;

@RestController
class PublicApiController {
    private static final int MAX_BODY = 64 * 1024;
    private final HttpClient client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(2)).build();
    private final Map<String, String> origins;

    PublicApiController(@Value("${routes.customers}") String customers,
            @Value("${routes.accounts}") String accounts, @Value("${routes.transfers}") String transfers) {
        origins = Map.of("customers", customers, "accounts", accounts, "transfers", transfers);
    }

    @RequestMapping("/api/v1/**")
    ResponseEntity<byte[]> forward(HttpServletRequest request) throws IOException {
        String path = request.getRequestURI();
        // Only accept literal public paths. Reject dot segments, encoded separators and matrix parameters.
        if (!path.matches("/api/v1/(customers|accounts|transfers)(/[a-zA-Z0-9-]+)*")) {
            throw new ResponseStatusException(HttpStatus.NOT_FOUND);
        }
        String origin = origins.get(path.split("/")[3]);
        String query = request.getQueryString();
        byte[] body = request.getInputStream().readNBytes(MAX_BODY + 1);
        if (body.length > MAX_BODY) {
            throw new ResponseStatusException(HttpStatus.CONTENT_TOO_LARGE);
        }
        HttpRequest.Builder outbound = HttpRequest.newBuilder(URI.create(origin + path + (query == null ? "" : "?" + query)))
                .timeout(Duration.ofSeconds(8))
                .method(request.getMethod(), HttpRequest.BodyPublishers.ofByteArray(body));
        if (request.getUserPrincipal() instanceof JwtAuthenticationToken auth) {
            outbound.header("Authorization", "Bearer " + auth.getToken().getTokenValue());
        }
        for (String name : List.of("Content-Type", "Accept", "Idempotency-Key")) {
            if (request.getHeader(name) != null) {
                outbound.header(name, request.getHeader(name));
            }
        }
        try {
            HttpResponse<byte[]> response = client.send(outbound.build(), HttpResponse.BodyHandlers.ofByteArray());
            var result = ResponseEntity.status(response.statusCode());
            for (String name : List.of("Content-Type", "Retry-After", "Allow", "WWW-Authenticate")) {
                response.headers().firstValue(name).ifPresent(value -> result.header(name, value));
            }
            // Created resources should be fetched through the same gateway.
            response.headers().firstValue("Location").map(URI::create)
                    .ifPresent(location -> result.location(URI.create(location.getRawPath())));
            return result.body(response.body());
        } catch (HttpTimeoutException ex) {
            throw new ResponseStatusException(HttpStatus.GATEWAY_TIMEOUT, "Service timed out", ex);
        } catch (IOException ex) {
            throw new ResponseStatusException(HttpStatus.BAD_GATEWAY, "Service unavailable", ex);
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, "Request interrupted", ex);
        }
    }
}
