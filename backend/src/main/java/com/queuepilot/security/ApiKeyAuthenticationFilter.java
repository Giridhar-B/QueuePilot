
package com.queuepilot.security;

import com.queuepilot.security.ApiKeyValidationService;

import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;

import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;
import java.util.UUID;

@Component
public class ApiKeyAuthenticationFilter extends OncePerRequestFilter {

    private final ApiKeyValidationService apiKeyValidationService;

    public ApiKeyAuthenticationFilter(
            ApiKeyValidationService apiKeyValidationService
    ) {
        this.apiKeyValidationService = apiKeyValidationService;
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

        try {
            UUID accountId = apiKeyValidationService.validate(rawApiKey);

            ApiKeyAuthenticationToken authentication =
                    new ApiKeyAuthenticationToken(accountId);

            SecurityContextHolder.getContext()
                    .setAuthentication(authentication);

            filterChain.doFilter(request, response);

        } catch (IllegalArgumentException exception) {
            SecurityContextHolder.clearContext();
            response.sendError(
                    HttpServletResponse.SC_UNAUTHORIZED,
                    "Invalid API key"
            );
        }
    }
}
