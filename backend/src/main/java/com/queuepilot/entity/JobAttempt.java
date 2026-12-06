
package com.queuepilot.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "job_attempts")
public class JobAttempt {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_id", nullable = false)
    private Job job;

    @Column(name = "attempt_number", nullable = false)
    private Integer attemptNumber;

    @Column(name = "worker_id", nullable = false, length = 150)
    private String workerId;

    @Column(name = "claim_token", nullable = false)
    private UUID claimToken;

    @Column(nullable = false, length = 30)
    private String status;

    @Column(name = "started_at", nullable = false, updatable = false)
    private Instant startedAt;

    @Column(name = "finished_at")
    private Instant finishedAt;

    @Column(name = "duration_ms")
    private Long durationMs;

    @Column(name = "error_message")
    private String errorMessage;

    @Column(name = "error_type", length = 150)
    private String errorType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(name = "error_details", columnDefinition = "jsonb")
    private Map<String, Object> errorDetails;

    protected JobAttempt() {
        // Required by JPA
    }

    public JobAttempt(
            Job job,
            Integer attemptNumber,
            String workerId,
            UUID claimToken,
            String status
    ) {
        this.job = job;
        this.attemptNumber = attemptNumber;
        this.workerId = workerId;
        this.claimToken = claimToken;
        this.status = status;
    }

    @jakarta.persistence.PrePersist
    protected void onCreate() {
        if (startedAt == null) {
            startedAt = Instant.now();
        }
    }

    public void markSucceeded(Instant completedAt) {
        validateRunningAttempt();
        validateCompletionTime(completedAt);

        this.status = "SUCCEEDED";
        this.finishedAt = completedAt;
        this.durationMs = calculateDuration(completedAt);

        this.errorMessage = null;
        this.errorType = null;
        this.errorDetails = null;
    }

    public void markFailed(
            String errorMessage,
            String errorType,
            Map<String, Object> errorDetails,
            Instant failedAt
    ) {
        validateRunningAttempt();
        validateCompletionTime(failedAt);

        if (errorMessage == null || errorMessage.isBlank()) {
            throw new IllegalArgumentException(
                    "Error message must not be blank"
            );
        }

        this.status = "FAILED";
        this.finishedAt = failedAt;
        this.durationMs = calculateDuration(failedAt);

        this.errorMessage = errorMessage;
        this.errorType = errorType;
        this.errorDetails = errorDetails;
    }

    public void markTimedOut(
            String errorMessage,
            Map<String, Object> errorDetails,
            Instant timedOutAt
    ) {
        validateRunningAttempt();
        validateCompletionTime(timedOutAt);

        if (errorMessage == null || errorMessage.isBlank()) {
            throw new IllegalArgumentException(
                    "Timeout message must not be blank"
            );
        }

        this.status = "TIMED_OUT";
        this.finishedAt = timedOutAt;
        this.durationMs = calculateDuration(timedOutAt);

        this.errorMessage = errorMessage;
        this.errorType = "JobLeaseExpiredException";
        this.errorDetails = errorDetails;
    }

    private void validateRunningAttempt() {
        if (!"RUNNING".equals(this.status)) {
            throw new IllegalStateException(
                    "Only running attempts can be completed"
            );
        }
    }

    private void validateCompletionTime(Instant completionTime) {
        if (completionTime == null) {
            throw new IllegalArgumentException(
                    "Completion time must not be null"
            );
        }

        if (startedAt != null && completionTime.isBefore(startedAt)) {
            throw new IllegalArgumentException(
                    "Completion time cannot be before start time"
            );
        }
    }

    private long calculateDuration(Instant completionTime) {
        if (startedAt == null) {
            throw new IllegalStateException(
                    "Attempt start time has not been initialized"
            );
        }

        return Duration.between(startedAt, completionTime).toMillis();
    }

    public UUID getId() {
        return id;
    }

    public Job getJob() {
        return job;
    }

    public Integer getAttemptNumber() {
        return attemptNumber;
    }

    public String getWorkerId() {
        return workerId;
    }

    public UUID getClaimToken() {
        return claimToken;
    }

    public String getStatus() {
        return status;
    }

    public Instant getStartedAt() {
        return startedAt;
    }

    public Instant getFinishedAt() {
        return finishedAt;
    }

    public Long getDurationMs() {
        return durationMs;
    }

    public String getErrorMessage() {
        return errorMessage;
    }

    public String getErrorType() {
        return errorType;
    }

    public Map<String, Object> getErrorDetails() {
        return errorDetails;
    }
}
