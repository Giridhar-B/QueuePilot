
// package com.queuepilot.entity;

// import jakarta.persistence.Column;
// import jakarta.persistence.Entity;
// import jakarta.persistence.FetchType;
// import jakarta.persistence.GeneratedValue;
// import jakarta.persistence.GenerationType;
// import jakarta.persistence.Id;
// import jakarta.persistence.JoinColumn;
// import jakarta.persistence.ManyToOne;
// import jakarta.persistence.Table;

// import org.hibernate.annotations.JdbcTypeCode;
// import org.hibernate.type.SqlTypes;

// import java.time.Instant;
// import java.util.Map;
// import java.util.UUID;

// @Entity
// @Table(name = "job_attempts")
// public class JobAttempt {

//     @Id
//     @GeneratedValue(strategy = GenerationType.UUID)
//     private UUID id;

//     @ManyToOne(fetch = FetchType.LAZY, optional = false)
//     @JoinColumn(name = "job_id", nullable = false)
//     private Job job;

//     @Column(name = "attempt_number", nullable = false)
//     private Integer attemptNumber;

//     @Column(name = "worker_id", nullable = false, length = 150)
//     private String workerId;

//     @Column(name = "claim_token", nullable = false)
//     private UUID claimToken;

//     @Column(nullable = false, length = 30)
//     private String status;

//     @Column(name = "started_at", nullable = false, updatable = false)
//     private Instant startedAt;

//     @Column(name = "finished_at")
//     private Instant finishedAt;

//     @Column(name = "duration_ms")
//     private Long durationMs;

//     @Column(name = "error_message")
//     private String errorMessage;

//     @Column(name = "error_type", length = 150)
//     private String errorType;

//     @JdbcTypeCode(SqlTypes.JSON)
//     @Column(name = "error_details", columnDefinition = "jsonb")
//     private Map<String, Object> errorDetails;

//     protected JobAttempt() {
//         // Required by JPA
//     }

//     @jakarta.persistence.PrePersist
//     protected void onCreate() {
//         if (startedAt == null) {
//             startedAt = Instant.now();
//         }
//     }
// }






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
