
package com.queuepilot.security;

import com.queuepilot.entity.ApiKey;
import com.queuepilot.repository.ApiKeyRepository;
import com.queuepilot.service.ApiKeyService;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.UUID;

@Service
public class ApiKeyValidationService {

    private final ApiKeyRepository apiKeyRepository;
    private final ApiKeyService apiKeyService;

    public ApiKeyValidationService(
            ApiKeyRepository apiKeyRepository,
            ApiKeyService apiKeyService
    ) {
        this.apiKeyRepository = apiKeyRepository;
        this.apiKeyService = apiKeyService;
    }

    @Transactional(readOnly = true)
    public UUID validate(String rawApiKey) {

        String keyHash = apiKeyService.hashApiKey(rawApiKey);

        ApiKey apiKey = apiKeyRepository.findByKeyHash(keyHash)
                .orElseThrow(() ->
                        new IllegalArgumentException("Invalid API key"));

        Instant now = Instant.now();

        if (apiKey.getRevokedAt() != null) {
            throw new IllegalArgumentException("Invalid API key");
        }

        if (apiKey.getExpiresAt() != null
                && !apiKey.getExpiresAt().isAfter(now)) {
            throw new IllegalArgumentException("Invalid API key");
        }

        return apiKey.getAccount().getId();
    }
}
