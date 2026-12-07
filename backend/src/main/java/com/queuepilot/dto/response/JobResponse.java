
package com.queuepilot.dto.response;

import com.queuepilot.entity.Job;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

public class JobResponse {

    private final UUID id;
    private final String jobType;
    private final String status;
    private final String priority;
    private final Map<String, Object> payload;
    private final Map<String, Object> result;
    private final Integer attemptCount;
    private final Integer maxAttempts;
    private final Integer timeoutSeconds;
    private final Instant availableAt;
    private final Instant scheduledFor;
    private final String lastError;
    private final Instant createdAt;
    private final Instant updatedAt;
    private final Instant completedAt;

    public JobResponse(Job job) {
        this.id = job.getId();
        this.jobType = job.getJobType();
        this.status = job.getStatus();
        this.priority = resolvePriority(job.getPriority());
        this.payload = job.getPayload();
        this.result = job.getResult();
        this.attemptCount = job.getAttemptCount();
        this.maxAttempts = job.getMaxAttempts();
        this.timeoutSeconds = job.getTimeoutSeconds();
        this.availableAt = job.getAvailableAt();
        this.scheduledFor = job.getScheduledFor();
        this.lastError = job.getLastError();
        this.createdAt = job.getCreatedAt();
        this.updatedAt = job.getUpdatedAt();
        this.completedAt = job.getCompletedAt();
    }

    private String resolvePriority(Integer priority) {
        if (priority == null) {
            return "NORMAL";
        }

        return switch (priority) {
            case 1 -> "LOW";
            case 2 -> "NORMAL";
            case 3 -> "HIGH";
            case 4 -> "CRITICAL";
            default -> "NORMAL";
        };
    }

    public UUID getId() {
        return id;
    }

    public String getJobType() {
        return jobType;
    }

    public String getStatus() {
        return status;
    }

    public String getPriority() {
        return priority;
    }

    public Map<String, Object> getPayload() {
        return payload;
    }

    public Map<String, Object> getResult() {
        return result;
    }

    public Integer getAttemptCount() {
        return attemptCount;
    }

    public Integer getMaxAttempts() {
        return maxAttempts;
    }

    public Integer getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public Instant getAvailableAt() {
        return availableAt;
    }

    public Instant getScheduledFor() {
        return scheduledFor;
    }

    public String getLastError() {
        return lastError;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getUpdatedAt() {
        return updatedAt;
    }

    public Instant getCompletedAt() {
        return completedAt;
    }
}
