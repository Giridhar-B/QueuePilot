
package com.queuepilot.security;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.dao.DataAccessException;
import org.springframework.http.MediaType;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

@Component
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private final ApiKeyValidationService apiKeyValidationService;
    private final ApiKeyRateLimiter apiKeyRateLimiter;

    public ApiKeyAuthenticationFilter(
            ApiKeyValidationService apiKeyValidationService,
            ApiKeyRateLimiter apiKeyRateLimiter
    ) {
        this.apiKeyValidationService = apiKeyValidationService;
        this.apiKeyRateLimiter = apiKeyRateLimiter;
    }

    @Override
    protected void doFilterInternal(
            HttpServletRequest request,
            HttpServletResponse response,
            FilterChain filterChain
    ) throws ServletException, IOException {

        String rawApiKey = request.getHeader("X-API-Key");

        if (!StringUtils.hasText(rawApiKey)) {
            filterChain.doFilter(request, response);
            return;
        }

        ValidatedApiKey validatedApiKey;
        boolean allowed;

        try {
            validatedApiKey =
                    apiKeyValidationService.validateWithIdentity(rawApiKey);

            allowed = apiKeyRateLimiter.isAllowed(
                    validatedApiKey.keyHash()
            );

        } catch (IllegalArgumentException exception) {
            SecurityContextHolder.clearContext();

            response.sendError(
                    HttpServletResponse.SC_UNAUTHORIZED,
                    "Invalid API key"
            );
            return;

        } catch (DataAccessException exception) {
            SecurityContextHolder.clearContext();

            response.sendError(
                    HttpServletResponse.SC_SERVICE_UNAVAILABLE,
                    "Authentication or rate-limiting service is unavailable"
            );
            return;
        }

        if (!allowed) {
            SecurityContextHolder.clearContext();

            response.setStatus(429);    

            response.setHeader(
                    "Retry-After",
                    String.valueOf(
                            apiKeyRateLimiter.getRetryAfterSeconds()
                    )
            );

            response.setContentType(MediaType.APPLICATION_JSON_VALUE);

            response.getWriter().write("""
                    {
                        "error": "rate_limit_exceeded",
                        "message": "API request limit exceeded"
                    }
                    """);

            return;
        }

        ApiKeyAuthenticationToken authentication =
                new ApiKeyAuthenticationToken(
                        validatedApiKey.accountId(),
                        validatedApiKey.keyHash()
                );

        SecurityContextHolder.getContext()
                .setAuthentication(authentication);

        // Keep downstream controller/service/database exceptions
        // outside the authentication and rate-limiter exception handling.
        filterChain.doFilter(request, response);
    }
}
