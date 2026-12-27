package com.nexabank.transaction.client;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.concurrent.atomic.AtomicInteger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class PostingTokenProviderTest {
    @Test
    void cachesServiceTokensAndRetriesAfterAuthenticationFailure() throws Exception {
        var calls = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/protocol/openid-connect/token", exchange -> {
            try (exchange) {
                int attempt = calls.incrementAndGet();
                String form = new String(exchange.getRequestBody().readAllBytes(), StandardCharsets.UTF_8);
                if (!form.contains("grant_type=client_credentials") || attempt == 2) {
                    exchange.sendResponseHeaders(503, -1);
                    return;
                }
                byte[] result = ("""
                        {"access_token":"token-%d","token_type":"Bearer","expires_in":300}
                        """).formatted(attempt).getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, result.length);
                exchange.getResponseBody().write(result);
            }
        });
        server.start();
        try {
            var provider = new PostingTokenProvider("http://127.0.0.1:" + server.getAddress().getPort(), "test",
                    java.time.Duration.ofSeconds(5));
            assertEquals("token-1", provider.token());
            assertEquals("token-1", provider.token());
            provider.invalidate();
            assertThrows(AccountClient.PostingUnavailableException.class, provider::token);
            assertEquals("token-3", provider.token());
        } finally {
            server.stop(0);
        }
    }
}
