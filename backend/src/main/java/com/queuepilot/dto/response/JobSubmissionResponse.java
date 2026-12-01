
package com.queuepilot.dto.response;

import java.time.Instant;
import java.util.UUID;

public record JobSubmissionResponse(
        UUID id,
        String type,
        String status,
        String priority,
        Integer attemptCount,
        Integer maxAttempts,
        Instant createdAt
) {
}
