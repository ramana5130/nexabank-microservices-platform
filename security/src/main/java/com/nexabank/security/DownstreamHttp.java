package com.nexabank.security;

import java.io.IOException;
import java.net.ConnectException;
import java.net.http.HttpClient;
import java.net.http.HttpConnectTimeoutException;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

public final class DownstreamHttp {
    public static final String HEADER = "X-Correlation-ID";
    private static final Logger log = LoggerFactory.getLogger(DownstreamHttp.class);

    private DownstreamHttp() {}

    public static String correlationId() {
        return MDC.get(HEADER);
    }

    static long elapsed(long start) {
        return TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
    }

    public static RestClient.Builder builder(String operation, Duration timeout) {
        var factory = new JdkClientHttpRequestFactory(HttpClient.newBuilder()
                .connectTimeout(timeout.compareTo(Duration.ofSeconds(2)) < 0 ? timeout : Duration.ofSeconds(2))
                .build());
        factory.setReadTimeout(timeout);
        return RestClient.builder().requestFactory(factory).requestInterceptor((request, body, execution) -> {
            String id = correlationId();
            if (id != null) request.getHeaders().set(HEADER, id);
            long start = System.nanoTime();
            try {
                var response = execution.execute(request, body);
                success(operation, start, response.getStatusCode().value());
                return response;
            } catch (IOException ex) {
                failure(operation, start, ex);
                throw ex;
            }
        });
    }

    public static void success(String operation, long start, int status) {
        log.info("correlationId={} downstream={} status={} elapsedMs={}",
                correlationId(), operation, status, elapsed(start));
    }

    public static void failure(String operation, long start, Exception ex) {
        String reason = ex instanceof HttpConnectTimeoutException ? "connect_timeout"
                : ex instanceof HttpTimeoutException || ex instanceof java.net.SocketTimeoutException ? "request_timeout"
                : ex instanceof ConnectException ? "connection_failed" : ex.getClass().getSimpleName();
        log.warn("correlationId={} downstream={} failure={} elapsedMs={}",
                correlationId(), operation, reason, elapsed(start));
    }
}
