package com.nexabank.gateway;

import com.nexabank.security.BankingSecurity;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.JWKSet;
import com.nimbusds.jose.jwk.RSAKey;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.JWTClaimsSet;
import com.nimbusds.jwt.SignedJWT;
import com.sun.net.httpserver.HttpServer;
import java.net.InetSocketAddress;
import java.net.URI;
import java.net.http.*;
import java.time.Instant;
import java.util.*;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.oauth2.jwt.JwtDecoder;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

import static org.junit.jupiter.api.Assertions.*;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class GatewaySecurityTest {
    private static final String ISSUER = "https://issuer.example/realms/test";
    private static volatile String forwarded;
    private static volatile String correlation;
    private static HttpServer stub;
    private static RSAKey key;

    @LocalServerPort int port;
    @Autowired JwtDecoder decoder;

    @DynamicPropertySource
    static void configure(DynamicPropertyRegistry properties) throws Exception {
        key = new RSAKeyGenerator(2048).keyID("test").generate();
        stub = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        stub.createContext("/keys", exchange -> {
            try (exchange) {
                byte[] jwks = new JWKSet(key.toPublicJWK()).toString().getBytes();
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, jwks.length);
                exchange.getResponseBody().write(jwks);
            }
        });
        stub.createContext("/", exchange -> {
            try (exchange) {
                forwarded = exchange.getRequestHeaders().getFirst("Authorization");
                correlation = exchange.getRequestHeaders().getFirst("X-Correlation-ID");
                exchange.sendResponseHeaders(204, -1);
            }
        });
        stub.start();
        String base = "http://127.0.0.1:" + stub.getAddress().getPort();
        String jwt = "spring.security.oauth2.resourceserver.jwt.";
        properties.add(jwt + "issuer-uri", () -> ISSUER);
        properties.add(jwt + "jwk-set-uri", () -> base + "/keys");
        properties.add(jwt + "audiences", () -> "nexabank-api");
        for (String route : List.of("customers", "accounts", "transfers")) {
            properties.add("routes." + route, () -> base);
        }
    }

    @AfterAll
    static void stop() {
        stub.stop(0);
    }

    private JWTClaimsSet.Builder claims() {
        return new JWTClaimsSet.Builder().issuer(ISSUER).subject("asha")
                .audience(List.of("account", "nexabank-api"))
                .expirationTime(Date.from(Instant.now().plusSeconds(300)))
                .claim("scope", "openid email")
                .claim("realm_access", Map.of("roles", List.of("CUSTOMER")));
    }

    private String sign(JWTClaimsSet.Builder claims, RSAKey signingKey) throws Exception {
        var signed = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims.build());
        signed.sign(new RSASSASigner(signingKey));
        return signed.serialize();
    }

    private HttpResponse<String> get(String path, String token) throws Exception {
        return send("GET", path, token);
    }

    private HttpResponse<String> send(String method, String path, String token) throws Exception {
        var request = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                .method(method, HttpRequest.BodyPublishers.noBody());
        if (token != null) request.header("Authorization", "Bearer " + token);
        try (var client = HttpClient.newHttpClient()) {
            return client.send(request.build(), HttpResponse.BodyHandlers.ofString());
        }
    }

    @Test
    void generatedCorrelationIdFlowsThroughGatewayAndSecurityErrors() throws Exception {
        var response = get("/api/v1/customers/me", sign(claims(), key));
        assertEquals(204, response.statusCode());
        assertEquals(correlation, response.headers().firstValue("X-Correlation-ID").orElseThrow());
        var denied = get("/api/v1/customers/me", null);
        assertEquals(401, denied.statusCode());
        assertNotEquals(correlation, denied.headers().firstValue("X-Correlation-ID").orElseThrow());
    }

    @ParameterizedTest
    @CsvSource({
            "POST, customers, CUSTOMER BANK_TELLER",
            "GET, customers/me, CUSTOMER",
            "GET, customers/42, CUSTOMER KYC_OFFICER BANK_TELLER BANK_MANAGER",
            "PATCH, customers/42/kyc, KYC_OFFICER",
            "POST, accounts, CUSTOMER",
            "GET, accounts?customerId=42, CUSTOMER",
            "GET, accounts/42, CUSTOMER",
            "POST, accounts/42/deposits, BANK_TELLER",
            "POST, accounts/42/freeze, BANK_MANAGER",
            "POST, transfers, CUSTOMER",
            "GET, transfers/42, CUSTOMER",
            "GET, accounts/42/freeze, NONE",
            "POST, accounts/42/unknown, NONE"
    })
    void enforcesRolesBeforeForwarding(String method, String route, String allowed) throws Exception {
        String path = "/api/v1/" + route;
        assertEquals(401, send(method, path, null).statusCode());
        for (String role : List.of("CUSTOMER", "KYC_OFFICER", "BANK_TELLER", "BANK_MANAGER", "ADMIN", "offline_access")) {
            String token = sign(claims().claim("realm_access", Map.of("roles", List.of(role))), key);
            forwarded = null;
            var response = send(method, path, token);
            if (List.of(allowed.split(" ")).contains(role)) {
                assertEquals(204, response.statusCode(), role);
                assertEquals("Bearer " + token, forwarded);
            } else {
                assertEquals(403, response.statusCode(), role);
                assertNull(forwarded, role);
            }
        }
    }

    @Test
    void usesAllRealmRolesButDoesNotTreatScopesAsRoles() throws Exception {
        var customer = claims().claim("scope", "openid KYC_OFFICER").claim("realm_access", null);
        String path = "/api/v1/customers/42/kyc";
        assertEquals(403, send("PATCH", path, sign(customer, key)).statusCode());
        var combined = claims().claim("realm_access", Map.of("roles", List.of("CUSTOMER", "KYC_OFFICER")));
        assertEquals(204, send("PATCH", path, sign(combined, key)).statusCode());
    }

    @Test
    void healthIsPublicButBankingNeedsAuthentication() throws Exception {
        assertEquals(200, get("/actuator/health", null).statusCode());
        for (String route : List.of("customers", "accounts", "transfers")) {
            var response = get("/api/v1/" + route, null);
            assertEquals(401, response.statusCode());
            assertEquals("Bearer", response.headers().firstValue("WWW-Authenticate").orElseThrow());
            assertTrue(response.body().contains("Unauthorized"));
        }
    }

    @Test
    void rejectsInvalidTokens() throws Exception {
        for (String token : List.of("malformed", sign(claims().issuer("https://other.example"), key),
                sign(claims().audience("account"), key), sign(claims().subject(""), key),
                sign(claims().expirationTime(null), key),
                sign(claims().expirationTime(Date.from(Instant.now().minusSeconds(180))), key),
                sign(claims(), new RSAKeyGenerator(2048).generate()))) {
            assertEquals(401, get("/api/v1/accounts", token).statusCode());
        }
    }

    @Test
    void validTokenCarriesRolesAndScopesAndIsRelayed() throws Exception {
        String token = sign(claims(), key);
        var authorities = BankingSecurity.authorities(decoder.decode(token));
        assertTrue(authorities.contains(new SimpleGrantedAuthority("ROLE_CUSTOMER")));
        assertTrue(authorities.contains(new SimpleGrantedAuthority("SCOPE_email")));
        assertEquals(204, get("/api/v1/customers/42", token).statusCode());
        assertEquals("Bearer " + token, forwarded);
        var denied = get("/internal/v1/accounts/transfers", token);
        assertEquals(403, denied.statusCode());
        assertTrue(denied.body().contains("Forbidden"));
    }
}
