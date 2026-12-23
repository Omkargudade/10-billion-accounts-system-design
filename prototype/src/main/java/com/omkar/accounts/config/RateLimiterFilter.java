package com.omkar.accounts.config;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.omkar.accounts.dto.ErrorResponse;
import com.omkar.accounts.util.TokenBucketRateLimiter;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.core.Ordered;
import org.springframework.core.annotation.Order;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

/**
 * Lightweight bounded admission control returning HTTP 429 when local request limits are exceeded.
 */
@Component
@Order(Ordered.HIGHEST_PRECEDENCE)
public class RateLimiterFilter extends OncePerRequestFilter {

    private final AppProperties.RateLimit config;
    private final TokenBucketRateLimiter limiter;
    private final ObjectMapper objectMapper;

    public RateLimiterFilter(AppProperties properties, ObjectMapper objectMapper) {
        this.config = properties.getRateLimit();
        this.objectMapper = objectMapper;
        this.limiter = new TokenBucketRateLimiter(config.getRequestsPerSecond(), config.getBurstCapacity());
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {
        if (!config.isEnabled() || !request.getRequestURI().startsWith("/api/v1/")) {
            filterChain.doFilter(request, response);
            return;
        }
        if (!limiter.tryAcquire()) {
            response.setStatus(HttpStatus.TOO_MANY_REQUESTS.value());
            response.setHeader("Retry-After", "1");
            response.setContentType(MediaType.APPLICATION_JSON_VALUE);
            ErrorResponse body = new ErrorResponse(
                    "RATE_LIMITED",
                    "RATE_LIMITED",
                    "Too many requests. Please slow down and retry shortly.",
                    true
            );
            objectMapper.writeValue(response.getOutputStream(), body);
            return;
        }
        filterChain.doFilter(request, response);
    }
}
