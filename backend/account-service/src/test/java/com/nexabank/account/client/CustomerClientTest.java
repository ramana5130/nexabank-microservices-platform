package com.nexabank.account.client;

import com.nexabank.account.common.BusinessException;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;

import static org.junit.jupiter.api.Assertions.*;

class CustomerClientTest {
    private HttpServer server;
    private CustomerClient client;

    @BeforeEach
    void setup() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        client = new CustomerClient("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(5));
        var jwt = Jwt.withTokenValue("test-token").header("alg", "RS256").subject("asha").build();
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(jwt, java.util.List.of()));
    }

    @AfterEach
    void cleanup() {
        SecurityContextHolder.clearContext();
        server.stop(0);
    }

    private void respond(int status, String body) {
        server.createContext("/api/v1/customers/me", exchange -> {
            try (exchange) {
                if (!"Bearer test-token".equals(exchange.getRequestHeaders().getFirst("Authorization"))) {
                    exchange.sendResponseHeaders(401, -1);
                    return;
                }
                byte[] json = body.getBytes(java.nio.charset.StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(status, json.length);
                exchange.getResponseBody().write(json);
            }
        });
        server.start();
    }

    @Test
    void forwardsAuthenticatedJwtToCurrentCustomerRoute() {
        UUID id = UUID.randomUUID();
        respond(200, "{\"customerId\":\"" + id + "\",\"kycStatus\":\"VERIFIED\"}");
        assertEquals(new CustomerClient.CustomerSnapshot(id, "VERIFIED"), client.getCurrentCustomer());
    }

    @ParameterizedTest
    @CsvSource({"401,401", "403,403", "404,404", "500,503", "200,502"})
    void failsClosedOnErrorsOrMissingCustomerId(int upstream, int expected) {
        respond(upstream, "{\"kycStatus\":\"VERIFIED\"}");
        assertEquals(expected, assertThrows(BusinessException.class, client::getCurrentCustomer).getStatus().value());
    }

    @Test
    void rejectsMissingCaller() {
        SecurityContextHolder.clearContext();
        assertEquals(401, assertThrows(BusinessException.class, client::getCurrentCustomer).getStatus().value());
    }
}
