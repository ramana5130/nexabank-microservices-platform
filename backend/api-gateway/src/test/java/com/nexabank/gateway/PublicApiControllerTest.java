package com.nexabank.gateway;

import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;

import static org.junit.jupiter.api.Assertions.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.*;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.*;

class PublicApiControllerTest {
    private HttpServer server;
    private MockMvc mvc;
    private final AtomicReference<String> received = new AtomicReference<>();

    @BeforeEach
    void start() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", exchange -> {
            try (exchange) {
                received.set(exchange.getRequestMethod() + " " + exchange.getRequestURI());
                if ("POST".equals(exchange.getRequestMethod())) {
                    exchange.getResponseHeaders().add("Location", "http://localhost:8083/api/v1/transfers/42");
                    byte[] body = exchange.getRequestBody().readAllBytes();
                    exchange.sendResponseHeaders("key".equals(exchange.getRequestHeaders()
                            .getFirst("Idempotency-Key")) ? 201 : 400, body.length);
                    exchange.getResponseBody().write(body);
                } else {
                    exchange.getResponseHeaders().add("Content-Type", "application/problem+json");
                    exchange.sendResponseHeaders(422, -1);
                }
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        mvc = MockMvcBuilders.standaloneSetup(new PublicApiController(
                url + "/customer", url + "/account", url + "/transaction")).build();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void forwardsTransferAndReturnsGatewayRelativeLocation() throws Exception {
        mvc.perform(post("/api/v1/transfers").header("Idempotency-Key", "key")
                        .contentType("application/json").content("{}"))
                .andExpect(status().isCreated()).andExpect(content().string("{}"))
                .andExpect(header().string("Location", "/api/v1/transfers/42"));
        assertEquals("POST /transaction/api/v1/transfers", received.get());
    }

    @Test
    void preservesQueryPatchAndBusinessErrors() throws Exception {
        mvc.perform(get("/api/v1/accounts?customerId=42")).andExpect(status().is(422));
        assertEquals("GET /account/api/v1/accounts?customerId=42", received.get());
        mvc.perform(patch("/api/v1/customers/42/kyc")).andExpect(status().is(422))
                .andExpect(header().string("Content-Type", "application/problem+json"));
        assertEquals("PATCH /customer/api/v1/customers/42/kyc", received.get());
    }

    @Test
    void neverForwardsInternalOrUnknownRoutes() throws Exception {
        mvc.perform(post("/internal/v1/accounts/transfers")).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/unknown")).andExpect(status().isNotFound());
        assertNull(received.get());
    }
}
