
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
import jakarta.persistence.Table;

import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Entity
@Table(name = "outbox_events")
public class OutboxEvent {

    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "job_id", nullable = false)
    private Job job;

    @Column(name = "event_type", nullable = false, length = 100)
    private String eventType;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> payload;

    @Column(name = "created_at", nullable = false, updatable = false)
    private Instant createdAt;

    @Column(name = "available_at", nullable = false)
    private Instant availableAt;

    @Column(name = "published_at")
    private Instant publishedAt;

    @Column(name = "lease_owner", length = 150)
    private String leaseOwner;

    @Column(name = "lease_expires_at")
    private Instant leaseExpiresAt;

    @Column(name = "publish_attempts", nullable = false)
    private Integer publishAttempts = 0;

    @Column(name = "last_attempt_at")
    private Instant lastAttemptAt;

    @Column(name = "last_error")
    private String lastError;

    protected OutboxEvent() {
        // Required by JPA
    }

    public OutboxEvent(
            Job job,
            String eventType,
            Map<String, Object> payload
    ) {
        this(job, eventType, payload, Instant.now());
    }

    public OutboxEvent(
            Job job,
            String eventType,
            Map<String, Object> payload,
            Instant availableAt
    ) {
        this.job = job;
        this.eventType = eventType;
        this.payload = payload;
        this.availableAt = availableAt;
    }

    public UUID getId() {
        return id;
    }

    public Job getJob() {
        return job;
    }

    public String getEventType() {
        return eventType;
    }

    public Map<String, Object> getPayload() {
        return payload;
    }

    public Instant getCreatedAt() {
        return createdAt;
    }

    public Instant getAvailableAt() {
        return availableAt;
    }

    public Instant getPublishedAt() {
        return publishedAt;
    }

    public String getLeaseOwner() {
        return leaseOwner;
    }

    public Instant getLeaseExpiresAt() {
        return leaseExpiresAt;
    }

    public Integer getPublishAttempts() {
        return publishAttempts;
    }

    public Instant getLastAttemptAt() {
        return lastAttemptAt;
    }

    public String getLastError() {
        return lastError;
    }

    @PrePersist
    protected void onCreate() {
        if (createdAt == null) {
            createdAt = Instant.now();
        }

        if (availableAt == null) {
            availableAt = createdAt;
        }
    }

    public void claimForPublishing(
            String owner,
            Instant now,
            Instant leaseExpiry
    ) {
        this.leaseOwner = owner;
        this.lastAttemptAt = now;
        this.leaseExpiresAt = leaseExpiry;
        this.publishAttempts++;
    }

    public void markPublished(Instant publishedAt) {
        this.publishedAt = publishedAt;
        this.leaseOwner = null;
        this.leaseExpiresAt = null;
        this.lastError = null;
    }

    public void recordPublishFailure(String error) {
        this.lastError = error;
    }
}
