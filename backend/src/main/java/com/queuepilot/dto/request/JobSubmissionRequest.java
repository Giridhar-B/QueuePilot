
package com.queuepilot.dto.request;

import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.time.Instant;
import java.util.Map;

public record JobSubmissionRequest(

        @NotBlank(message = "Job type is required")
        @Size(max = 100, message = "Job type must not exceed 100 characters")
        String type,

        @NotEmpty(message = "Job payload must not be empty")
        Map<String, Object> payload,

        String priority,

        @Min(value = 1, message = "Maximum attempts must be at least 1")
        @Max(value = 20, message = "Maximum attempts must not exceed 20")
        Integer maxAttempts,

        @Min(value = 1, message = "Timeout must be at least 1 second")
        @Max(value = 86400, message = "Timeout must not exceed 86400 seconds")
        Integer timeoutSeconds,

        Instant availableAt
) {
}
