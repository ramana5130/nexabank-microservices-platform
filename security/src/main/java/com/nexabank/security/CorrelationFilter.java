package com.nexabank.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import java.io.IOException;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.slf4j.MDC;
import org.springframework.core.Ordered;
import org.springframework.web.filter.OncePerRequestFilter;

/** Trace identifier only. Never used for authentication or idempotency. */
public final class CorrelationFilter extends OncePerRequestFilter implements Ordered {
    private static final Logger log = LoggerFactory.getLogger(CorrelationFilter.class);

    @Override
    public int getOrder() {
        return Ordered.HIGHEST_PRECEDENCE + 10;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        String id = request.getHeader(DownstreamHttp.HEADER);
        if (id == null || !id.matches("[a-zA-Z0-9._-]{1,64}")) {
            id = UUID.randomUUID().toString();
        }
        response.setHeader(DownstreamHttp.HEADER, id);
        long start = System.nanoTime();
        String previous = MDC.get(DownstreamHttp.HEADER);
        MDC.put(DownstreamHttp.HEADER, id);
        try {
            chain.doFilter(request, response);
        } finally {
            if (!request.getRequestURI().startsWith("/actuator/")) {
                log.info("correlationId={} inbound method={} status={} elapsedMs={}", id,
                        request.getMethod(), response.getStatus(), DownstreamHttp.elapsed(start));
            }
            if (previous == null) MDC.remove(DownstreamHttp.HEADER);
            else MDC.put(DownstreamHttp.HEADER, previous);
        }
    }
}
