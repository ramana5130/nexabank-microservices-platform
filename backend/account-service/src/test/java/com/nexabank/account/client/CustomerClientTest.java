package com.nexabank.account.client;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class CustomerClientTest {
    @Test
    void readsKycFromPublicCustomerRoute() throws Exception {
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        UUID id = UUID.randomUUID();
        server.createContext("/api/v1/customers/" + id, exchange -> {
            try (exchange) {
                byte[] json = ("{\"id\":\"" + id + "\",\"kycStatus\":\"VERIFIED\",\"extra\":true}").getBytes();
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, json.length);
                exchange.getResponseBody().write(json);
            }
        });
        server.start();
        try {
            var client = new CustomerClient("http://127.0.0.1:" + server.getAddress().getPort(), Duration.ofSeconds(5));
            assertEquals(new CustomerClient.CustomerSnapshot(id, "VERIFIED"), client.getCustomer(id));
        } finally {
            server.stop(0);
        }
    }
}
