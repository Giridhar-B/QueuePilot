
package com.queuepilot.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.PreUpdate;
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "jobs")
public class Job {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "account_id", nullable = false)
    private Account account;

    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "schedule_id")
    private Schedule schedule;

    @Column(name = "job_type", nullable = false, length = 100)
    private String jobType;

    @Column(nullable = false, length = 30)
    private String status;

    @Column(nullable = false)
    private Integer priority = 2;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> payload;

    @Column(name = "idempotency_key", length = 255)
    private String idempotencyKey;

    @Column(name = "attempt_count", nullable = false)
    private Integer attemptCount = 0;

    @Column(name = "max_attempts", nullable = false)
    private Integer maxAttempts = 3;

    @Column(name = "available_at", nullable = false)
    private Instant availableAt;

    @Column(name = "scheduled_for")
    private Instant scheduledFor;

    @Column(name = "timeout_seconds", nullable = false)
    private Integer timeoutSeconds = 300;

    @Column(name = "worker_id", length = 150)
    private String workerId;

    @Column(name = "claim_token")
    private UUID claimToken;

    @Column(name = "claimed_at")
    private Instant claimedAt;

    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(name = "heartbeat_at")
    private Instant heartbeatAt;

    @Column(name = "cancel_requested_at")
    private Instant cancelRequestedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(columnDefinition = "jsonb")
    private Map<String, Object> result;

    @Column(name = "last_error")
    private String lastError;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "updated_at", nullable = false)
    private Instant updatedAt;

    @Column(name = "completed_at")
    private Instant completedAt;

    protected Job() {
        // Required by JPA
    }

    public Job(
            Account account,
            String jobType,
            String status,
            Map<String, Object> payload
    ) {
        this.account = account;
        this.jobType = jobType;
        this.status = status;
        this.payload = payload;
    }

    public Job(
            Account account,
            String jobType,
            String status,
            Map<String, Object> payload,
            Integer priority,
            String idempotencyKey,
            Integer maxAttempts,
            Integer timeoutSeconds,
            Instant availableAt
    ) {
        this.account = account;
        this.jobType = jobType;
        this.status = status;
        this.payload = payload;
        this.priority = priority != null ? priority : 2;
        this.idempotencyKey = idempotencyKey;
        this.maxAttempts = maxAttempts != null ? maxAttempts : 3;
        this.timeoutSeconds = timeoutSeconds != null ? timeoutSeconds : 300;
        this.availableAt = availableAt;
    }

    public UUID getId() {
        return id;
    }

    public Account getAccount() {
        return account;
    }

    public Schedule getSchedule() {
        return schedule;
    }

    public String getJobType() {
        return jobType;
    }

    public String getStatus() {
        return status;
    }

    public Integer getPriority() {
        return priority;
    }

    public Map<String, Object> getPayload() {
        return payload;
    }

    public String getIdempotencyKey() {
        return idempotencyKey;
    }

    public Integer getAttemptCount() {
        return attemptCount;
    }

    public Integer getMaxAttempts() {
        return maxAttempts;
    }

    public Instant getAvailableAt() {
        return availableAt;
    }

    public Instant getScheduledFor() {
        return scheduledFor;
    }

    public Integer getTimeoutSeconds() {
        return timeoutSeconds;
    }

    public String getWorkerId() {
        return workerId;
    }

    public UUID getClaimToken() {
        return claimToken;
    }

    public Instant getClaimedAt() {
        return claimedAt;
    }

    public Instant getLeaseExpiresAt() {
        return leaseExpiresAt;
    }

    public Instant getHeartbeatAt() {
        return heartbeatAt;
    }

    public Instant getCancelRequestedAt() {
        return cancelRequestedAt;
    }

    public Map<String, Object> getResult() {
        return result;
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

    public void claim(
            String workerId,
            UUID claimToken,
            Instant claimedAt,
            Instant leaseExpiresAt
    ) {
        if (!"QUEUED".equals(status) && !"RETRY_WAIT".equals(status)) {
            throw new IllegalStateException(
                    "Only queued or retry-wait jobs can be claimed"
            );
        }

        if (attemptCount >= maxAttempts) {
            throw new IllegalStateException(
                    "Job has exhausted its maximum attempts"
            );
        }

        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException(
                    "Worker ID must not be blank"
            );
        }

        if (claimToken == null || claimedAt == null || leaseExpiresAt == null) {
            throw new IllegalArgumentException(
                    "Claim token and claim timestamps must not be null"
            );
        }

        if (!leaseExpiresAt.isAfter(claimedAt)) {
            throw new IllegalArgumentException(
                    "Lease expiration must be after claim time"
            );
        }

        this.status = "RUNNING";
        this.workerId = workerId;
        this.claimToken = claimToken;
        this.claimedAt = claimedAt;
        this.heartbeatAt = claimedAt;
        this.leaseExpiresAt = leaseExpiresAt;
        this.attemptCount++;
        this.completedAt = null;
    }

    public void renewLease(
            UUID expectedClaimToken,
            Instant heartbeatAt,
            Instant newLeaseExpiresAt
    ) {
        validateActiveClaim(expectedClaimToken);

        if (heartbeatAt == null || newLeaseExpiresAt == null) {
            throw new IllegalArgumentException(
                    "Heartbeat and lease expiration timestamps must not be null"
            );
        }

        if (!newLeaseExpiresAt.isAfter(heartbeatAt)) {
            throw new IllegalArgumentException(
                    "Lease expiration must be after heartbeat time"
            );
        }

        if (leaseExpiresAt == null || !leaseExpiresAt.isAfter(heartbeatAt)) {
            throw new IllegalStateException(
                    "Cannot renew an expired lease"
            );
        }

        if (!newLeaseExpiresAt.isAfter(leaseExpiresAt)) {
            throw new IllegalArgumentException(
                    "New lease expiration must extend the current lease"
            );
        }

        this.heartbeatAt = heartbeatAt;
        this.leaseExpiresAt = newLeaseExpiresAt;
    }    




    public void markSucceeded(
            UUID expectedClaimToken,
            Map<String, Object> result,
            Instant completedAt
    ) {
        validateActiveClaim(expectedClaimToken);

        if (completedAt == null) {
            throw new IllegalArgumentException(
                    "Completion time must not be null"
            );
        }

        this.status = "SUCCEEDED";
        this.result = result;
        this.lastError = null;
        this.completedAt = completedAt;

        clearClaim();
    }

    public void markFailed(
            UUID expectedClaimToken,
            String error,
            Instant failedAt,
            Instant retryAt
    ) {
        validateActiveClaim(expectedClaimToken);

        if (failedAt == null) {
            throw new IllegalArgumentException(
                    "Failure time must not be null"
            );
        }

        if (error == null || error.isBlank()) {
            throw new IllegalArgumentException(
                    "Failure reason must not be blank"
            );
        }

        this.lastError = error;
        this.result = null;

        if (attemptCount < maxAttempts && retryAt != null) {
            if (!retryAt.isAfter(failedAt)) {
                throw new IllegalArgumentException(
                        "Retry time must be after failure time"
                );
            }

            this.status = "RETRY_WAIT";
            this.availableAt = retryAt;
            this.completedAt = null;
        } else {
            this.status = "DEAD";
            this.completedAt = failedAt;
        }

        clearClaim();
    }

    private void validateActiveClaim(UUID expectedClaimToken) {
        if (!"RUNNING".equals(status)) {
            throw new IllegalStateException(
                    "Only running jobs can complete execution"
            );
        }

        if (expectedClaimToken == null
                || !expectedClaimToken.equals(claimToken)) {
            throw new IllegalStateException(
                    "Claim token does not match the active job claim"
            );
        }
    }

    private void clearClaim() {
        this.workerId = null;
        this.claimToken = null;
        this.claimedAt = null;
        this.leaseExpiresAt = null;
        this.heartbeatAt = null;
    }

    @PrePersist
    protected void onCreate() {
        Instant now = Instant.now();

        createdAt = now;
        updatedAt = now;

        if (availableAt == null) {
            availableAt = now;
        }
    }

    @PreUpdate
    protected void onUpdate() {
        updatedAt = Instant.now();
    }
}
