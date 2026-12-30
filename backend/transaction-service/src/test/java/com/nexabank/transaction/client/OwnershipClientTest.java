package com.nexabank.transaction.client;

import static org.junit.jupiter.api.Assertions.*;

import com.nexabank.transaction.common.BusinessException;
import com.nexabank.security.DownstreamHttp;
import org.slf4j.MDC;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

class OwnershipClientTest {
    private final UUID owner = UUID.randomUUID();
    private final UUID source = UUID.randomUUID();
    private HttpServer server;
    private OwnershipClient client;

    @BeforeEach
    void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        client = new OwnershipClient("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(5));
        var jwt = Jwt.withTokenValue("customer-token").header("alg", "RS256").subject("asha").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, List.of()));
        server.start();
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        server.stop(0);
    }

    private void reply(String path, int status, String body) {
        server.createContext(path, exchange -> {
            try (exchange) {
                if (!"Bearer customer-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                byte[] json = body.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, json.length);
                exchange.getResponseBody().write(json);
            }
        });
    }

    private void respondWithOwner(UUID accountOwner) {
        reply("/api/v1/customers/me", 200, "{\"customerId\":\"" + owner + "\",\"kycStatus\":\"VERIFIED\"}");
        reply("/api/v1/accounts/" + source, 200, "{\"customerId\":\"" + accountOwner + "\",\"id\":\"" + source + "\"}");
    }

    @Test
    void bothLookupsUseCustomerToken() {
        respondWithOwner(owner);
        assertEquals(owner, client.requireOwnedSource(source));
    }

    @Test
    void rejectsForeignAccountEvenIfReturnedByGateway() {
        respondWithOwner(UUID.randomUUID());
        assertEquals(404, assertThrows(BusinessException.class, () -> client.requireOwnedSource(source)).getStatus().value());
    }

    @Test
    void slowLookupPropagatesCorrelationAndReturns503() {
        var trace = new java.util.concurrent.atomic.AtomicReference<String>();
        var release = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/api/v1/customers/me", exchange -> {
            try (exchange) {
                trace.set(exchange.getRequestHeaders().getFirst(DownstreamHttp.HEADER));
                release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        var impatient = new OwnershipClient("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofMillis(500));
        try (var ignored = MDC.putCloseable(DownstreamHttp.HEADER, "test-lookup")) {
            var error = assertThrows(BusinessException.class, () -> impatient.requireOwnedSource(source));
            assertEquals(503, error.getStatus().value());
            assertEquals("test-lookup", trace.get());
        } finally {
            release.countDown();
        }
    }

    @Test
    void failsClosedWhenCustomerServiceIsDown() {
        reply("/api/v1/customers/me", 500, "{}");
        assertEquals(503, assertThrows(BusinessException.class, client::currentCustomerId).getStatus().value());
    }
}
