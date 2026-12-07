
package com.queuepilot.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Map;

public record JobSubmissionRequest(

        @NotBlank
        @Size(max = 100)
        String type,

        @NotEmpty
        @Size(max = 100)
        Map<String, Object> payload,

        @Size(max = 20)
        String priority,

        @Min(1)
        @Max(20)
        Integer maxAttempts,

        @Min(1)
        @Max(86400)
        Integer timeoutSeconds,

        Instant availableAt
) {
}
