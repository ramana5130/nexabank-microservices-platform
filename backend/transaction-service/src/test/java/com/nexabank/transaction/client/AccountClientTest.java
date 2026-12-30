package com.nexabank.transaction.client;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class AccountClientTest {
    @Test
    void postsReferenceAndDistinguishesConflictFromRejection() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        UUID id = UUID.randomUUID();
        UUID owner = UUID.randomUUID();
        var status = new java.util.concurrent.atomic.AtomicInteger(204);
        server.createContext("/internal/v1/accounts/transfers", exchange -> {
            try (exchange) {
                String json = new String(exchange.getRequestBody().readAllBytes());
                boolean valid = exchange.getRequestMethod().equals("POST") && json.contains(id.toString()) && json.contains(owner.toString())
                        && "Bearer service-token".equals(exchange.getRequestHeaders().getFirst("Authorization"));
                exchange.sendResponseHeaders(valid ? status.get() : 400, -1);
            }
        });
        server.start();
        try {
            var tokens = org.mockito.Mockito.mock(PostingTokenProvider.class);
            org.mockito.Mockito.when(tokens.token()).thenReturn("service-token");
            var client = new AccountClient("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(5), tokens);
            UUID source = UUID.randomUUID();
            UUID target = UUID.randomUUID();
            Runnable post = () -> client.postTransfer(id, owner, source, target, java.math.BigDecimal.TEN, "INR");
            post.run();
            status.set(401);
            assertThrows(AccountClient.PostingUnavailableException.class, post::run);
            org.mockito.Mockito.verify(tokens).invalidate();
            status.set(409);
            assertThrows(AccountClient.PostingUnavailableException.class, post::run);
            status.set(422);
            assertThrows(AccountClient.PostingRejectedException.class, post::run);
        } finally {
            server.stop(0);
        }
    }
}
