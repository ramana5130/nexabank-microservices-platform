package com.nexabank.e2e;

import com.nimbusds.jose.*;
import com.nimbusds.jose.crypto.RSASSASigner;
import com.nimbusds.jose.jwk.gen.RSAKeyGenerator;
import com.nimbusds.jwt.*;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.*;
import java.util.concurrent.atomic.AtomicBoolean;

final class TestIssuer implements AutoCloseable {
    private final HttpServer server;
    private final RSASSASigner signer;
    private final AtomicBoolean delayNext = new AtomicBoolean();
    final String issuer;
    final String secret = UUID.randomUUID().toString();

    TestIssuer() throws Exception {
        var key = new RSAKeyGenerator(2048).keyID("test").generate();
        signer = new RSASSASigner(key);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        issuer = "http://127.0.0.1:" + server.getAddress().getPort();
        server.createContext("/protocol/openid-connect/certs", x ->
                reply(x, 200, "{\"keys\":[" + key.toPublicJWK() + "]}"));
        server.createContext("/protocol/openid-connect/token", this::issuePostingToken);
        server.start();
    }

    void delayNextGrant() { delayNext.set(true); }

    private void issuePostingToken(HttpExchange x) throws IOException {
        String credentials = "transaction-service:" + secret;
        String expected = "Basic " + Base64.getEncoder().encodeToString(credentials.getBytes(StandardCharsets.UTF_8));
        if (!expected.equals(x.getRequestHeaders().getFirst("Authorization"))
                || !new String(x.getRequestBody().readAllBytes(), StandardCharsets.UTF_8)
                        .contains("grant_type=client_credentials")) {
            reply(x, 401, "{}");
            return;
        }
        if (delayNext.getAndSet(false)) {
            try { Thread.sleep(4000); }
            catch (InterruptedException e) { Thread.currentThread().interrupt(); }
        }
        String token = jwt("service", "account-posting", "transaction-service", "");
        reply(x, 200, "{\"access_token\":\"" + token + "\",\"token_type\":\"Bearer\",\"expires_in\":600}");
    }

    String jwt(String subject, String audience, String client, String role) {
        var now = Instant.now();
        var claims = new JWTClaimsSet.Builder().issuer(issuer).subject(subject).audience(audience)
                .issueTime(Date.from(now)).expirationTime(Date.from(now.plusSeconds(600)))
                .claim("azp", client).claim("realm_access", Map.of("roles", List.of(role))).build();
        var token = new SignedJWT(new JWSHeader.Builder(JWSAlgorithm.RS256).keyID("test").build(), claims);
        try { token.sign(signer); }
        catch (JOSEException e) { throw new IllegalStateException(e); }
        return token.serialize();
    }

    private static void reply(HttpExchange x, int status, String json) throws IOException {
        try (x) {
            byte[] bytes = json.getBytes(StandardCharsets.UTF_8);
            x.getResponseHeaders().set("Content-Type", "application/json");
            x.sendResponseHeaders(status, bytes.length);
            x.getResponseBody().write(bytes);
        }
    }

    public void close() { server.stop(0); }
}
