
package com.queuepilot.repository;

import com.queuepilot.entity.Job;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import org.springframework.data.jpa.repository.Modifying;

import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface JobRepository extends JpaRepository<Job, UUID> {

    Optional<Job> findByAccount_IdAndIdempotencyKey(
            UUID accountId,
            String idempotencyKey
    );

    // Account-scoped job retrieval
    Optional<Job> findByAccount_IdAndId(
            UUID accountId,
            UUID jobId
    );

    // Account-scoped paginated job listing
    Page<Job> findByAccount_Id(
            UUID accountId,
            Pageable pageable
    );

    // Account-scoped paginated job listing filtered by status
    Page<Job> findByAccount_IdAndStatus(
            UUID accountId,
            String status,
            Pageable pageable
    );

    @Modifying
    @Query(value = """
            UPDATE jobs
            SET status = 'DEAD',
                last_error = COALESCE(
                    last_error,
                    'Maximum attempts exhausted'
                ),
                completed_at = :now,
                updated_at = :now
            WHERE status IN ('QUEUED', 'RETRY_WAIT')
              AND attempt_count >= max_attempts
            """, nativeQuery = true)
    int failExhaustedJobs(@Param("now") Instant now);

    @Query(value = """
            SELECT *
            FROM jobs
            WHERE status IN ('QUEUED', 'RETRY_WAIT')
              AND available_at <= :now
              AND (scheduled_for IS NULL OR scheduled_for <= :now)
              AND attempt_count < max_attempts
            ORDER BY priority DESC, available_at ASC, created_at ASC
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Job> findJobsToClaim(
            @Param("now") Instant now,
            @Param("batchSize") int batchSize
    );

    @Query(value = """
            SELECT *
            FROM jobs
            WHERE id = :jobId
              AND status IN ('QUEUED', 'RETRY_WAIT')
              AND available_at <= :now
              AND (scheduled_for IS NULL OR scheduled_for <= :now)
              AND attempt_count < max_attempts
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    Optional<Job> findJobToClaimById(
            @Param("jobId") UUID jobId,
            @Param("now") Instant now
    );

    @Query(value = """
            SELECT *
            FROM jobs
            WHERE status = 'RUNNING'
              AND lease_expires_at <= :now
            ORDER BY lease_expires_at ASC
            LIMIT :batchSize
            FOR UPDATE SKIP LOCKED
            """, nativeQuery = true)
    List<Job> findExpiredRunningJobs(
            @Param("now") Instant now,
            @Param("batchSize") int batchSize
    );

    @Query(value = """
            SELECT *
            FROM jobs
            WHERE id = :jobId
            FOR UPDATE
            """, nativeQuery = true)
    Optional<Job> findByIdForUpdate(@Param("jobId") UUID jobId);
}
