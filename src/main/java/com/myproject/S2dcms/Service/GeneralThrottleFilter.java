package com.myproject.S2dcms.Service;

import com.myproject.S2dcms.Exception.QuotaExceededException;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Broad per-IP throttle across every /api request. Stops a stranger (or a
 * buggy loop in the SPA) from rapidly pressing buttons on any endpoint.
 * CORS preflight (OPTIONS) is never counted.
 */
public class GeneralThrottleFilter extends OncePerRequestFilter {

    private final QuotaService quotaService;

    public GeneralThrottleFilter(QuotaService quotaService) {
        this.quotaService = quotaService;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain chain)
            throws ServletException, IOException {
        if ("OPTIONS".equals(request.getMethod())) {
            chain.doFilter(request, response);
            return;
        }
        try {
            String ip = clientIp(request);
            quotaService.enforceIpThrottle(ip);
        } catch (QuotaExceededException e) {
            response.setStatus(429);
            response.setHeader("Retry-After", String.valueOf(e.getRetryAfterSeconds()));
            response.setContentType("application/json");
            response.getWriter().write("{\"message\":\"" + escape(e.getMessage()) + "\",\"error\":\"" + escape(e.getMessage()) + "\"}");
            return;
        }
        chain.doFilter(request, response);
    }

    /** Trust the last X-Forwarded-For hop (appended by the edge proxy); fall back to the socket address. */
    private String clientIp(HttpServletRequest request) {
        String xff = request.getHeader("X-Forwarded-For");
        if (xff != null && !xff.isBlank()) {
            String[] hops = xff.split(",");
            return hops[hops.length - 1].trim();
        }
        return request.getRemoteAddr() != null ? request.getRemoteAddr() : "unknown";
    }

    private String escape(String value) {
        return value.replace("\\", "\\\\").replace("\"", "\\\"");
    }
}
