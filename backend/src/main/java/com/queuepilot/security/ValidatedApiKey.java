package com.queuepilot.security;

import java.util.UUID;

public record ValidatedApiKey(
        UUID accountId,
        String keyHash
) {
}