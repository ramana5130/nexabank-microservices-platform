package com.nexabank.gateway;

import com.nexabank.security.CorrelationFilter;
import com.nexabank.security.DownstreamHttp;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.time.Duration;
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
                url + "/customer", url + "/account", url + "/transaction",
                Duration.ofSeconds(2), Duration.ofSeconds(5), Duration.ofSeconds(9), Duration.ofSeconds(32))).build();
    }

    @AfterEach
    void stop() {
        server.stop(0);
    }

    @Test
    void transferTimeoutReturnsProblemAndNeverResubmits() throws Exception {
        var attempts = new java.util.concurrent.atomic.AtomicInteger();
        var release = new java.util.concurrent.CountDownLatch(1);
        server.createContext("/slow/", exchange -> {
            try (exchange) {
                attempts.incrementAndGet();
                received.set(exchange.getRequestHeaders().getFirst(DownstreamHttp.HEADER));
                release.await(5, java.util.concurrent.TimeUnit.SECONDS);
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        });
        String url = "http://127.0.0.1:" + server.getAddress().getPort();
        Duration normal = Duration.ofSeconds(3);
        var slow = MockMvcBuilders.standaloneSetup(new PublicApiController(url, url, url + "/slow",
                normal, normal, normal, Duration.ofMillis(500))).addFilters(new CorrelationFilter()).build();
        try {
            slow.perform(post("/api/v1/transfers").header(DownstreamHttp.HEADER, "test-123"))
                    .andExpect(status().isGatewayTimeout())
                    .andExpect(header().string(DownstreamHttp.HEADER, "test-123"))
                    .andExpect(content().contentTypeCompatibleWith("application/problem+json"))
                    .andExpect(jsonPath("$.status").value(504))
                    .andExpect(jsonPath("$.detail").value(org.hamcrest.Matchers.containsString("same Idempotency-Key")));
            assertEquals("test-123", received.get());
            assertEquals(1, attempts.get());
            assertNull(DownstreamHttp.correlationId());
        } finally {
            release.countDown();
        }
    }

    @Test
    void replacesInvalidTraceHeader() throws Exception {
        var request = new org.springframework.mock.web.MockHttpServletRequest();
        request.addHeader(DownstreamHttp.HEADER, "invalid header");
        var response = new org.springframework.mock.web.MockHttpServletResponse();
        new CorrelationFilter().doFilter(request, response, (req, res) ->
                assertEquals(response.getHeader(DownstreamHttp.HEADER), DownstreamHttp.correlationId()));
        java.util.UUID.fromString(response.getHeader(DownstreamHttp.HEADER));
        assertNull(DownstreamHttp.correlationId());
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
