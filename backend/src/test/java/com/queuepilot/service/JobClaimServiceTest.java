
package com.queuepilot.service;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.entity.JobAttempt;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.JobAttemptRepository;
import com.queuepilot.repository.JobRepository;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(JobClaimService.class)
class JobClaimServiceTest {

    @Autowired
    private JobClaimService jobClaimService;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private JobAttemptRepository jobAttemptRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private EntityManager entityManager;

    @Test
    void shouldClaimEligibleJobAndCreateAttemptHistory() {

        Account account = accountRepository.save(
                new Account("Job Claim Test Account")
        );

        Job job = jobRepository.save(
                new Job(
                        account,
                        "EMAIL",
                        "QUEUED",
                        Map.of(
                                "to", "test@example.com",
                                "subject", "Claim Test",
                                "body", "Testing job claiming"
                        )
                )
        );

        entityManager.flush();
        entityManager.clear();

        List<Job> claimedJobs = jobClaimService.claimJobs(
                "worker-1",
                5,
                Duration.ofMinutes(5)
        );

        entityManager.flush();
        entityManager.clear();

        assertThat(claimedJobs).hasSize(1);

        Job claimedJob = jobRepository.findById(job.getId())
                .orElseThrow();

        assertThat(claimedJob.getStatus()).isEqualTo("RUNNING");
        assertThat(claimedJob.getAttemptCount()).isEqualTo(1);
        assertThat(claimedJob.getWorkerId()).isEqualTo("worker-1");
        assertThat(claimedJob.getClaimToken()).isNotNull();
        assertThat(claimedJob.getClaimedAt()).isNotNull();
        assertThat(claimedJob.getHeartbeatAt())
                .isEqualTo(claimedJob.getClaimedAt());
        assertThat(claimedJob.getLeaseExpiresAt())
                .isAfter(claimedJob.getClaimedAt());

        List<JobAttempt> attempts = jobAttemptRepository.findAll();

        assertThat(attempts).hasSize(1);

        JobAttempt attempt = attempts.get(0);

        assertThat(attempt.getJob().getId()).isEqualTo(job.getId());
        assertThat(attempt.getAttemptNumber()).isEqualTo(1);
        assertThat(attempt.getWorkerId()).isEqualTo("worker-1");
        assertThat(attempt.getClaimToken())
                .isEqualTo(claimedJob.getClaimToken());
        assertThat(attempt.getStatus()).isEqualTo("RUNNING");
        assertThat(attempt.getStartedAt()).isNotNull();
    }

    @Test
    void shouldFailJobsThatHaveExhaustedAttempts() {

        Account account = accountRepository.save(
                new Account("Exhausted Job Test Account")
        );

        Job job = jobRepository.save(
                new Job(
                        account,
                        "EMAIL",
                        "QUEUED",
                        Map.of(
                                "to", "test@example.com",
                                "subject", "Exhausted Test",
                                "body", "Testing exhausted attempts"
                        )
                )
        );

        entityManager.flush();

        // Simulate a job that has exhausted all its attempts.
        entityManager.createNativeQuery("""
                UPDATE jobs
                SET attempt_count = 3,
                    max_attempts = 3
                WHERE id = :jobId
                """)
                .setParameter("jobId", job.getId())
                .executeUpdate();

        entityManager.clear();

        List<Job> claimedJobs = jobClaimService.claimJobs(
                "worker-exhausted-test",
                5,
                Duration.ofMinutes(5)
        );

        entityManager.flush();
        entityManager.clear();

        Job updatedJob = jobRepository.findById(job.getId())
                .orElseThrow();

        assertThat(updatedJob.getStatus()).isEqualTo("FAILED");
        assertThat(updatedJob.getAttemptCount()).isEqualTo(3);

        // Verify last_error directly in the database.
        String lastError = (String) entityManager.createNativeQuery("""
                SELECT last_error
                FROM jobs
                WHERE id = :jobId
                """)
                .setParameter("jobId", job.getId())
                .getSingleResult();

        assertThat(lastError).isEqualTo("Maximum attempts exhausted");

        // Verify completed_at directly in the database.
        Object completedAt = entityManager.createNativeQuery("""
                SELECT completed_at
                FROM jobs
                WHERE id = :jobId
                """)
                .setParameter("jobId", job.getId())
                .getSingleResult();

        assertThat(completedAt).isNotNull();

        assertThat(claimedJobs).isEmpty();
        assertThat(jobAttemptRepository.findAll()).isEmpty();
    }

    @Test
    void shouldClaimHigherPriorityJobsFirstAndSkipFutureScheduledJobs() {

        Account account = accountRepository.save(
                new Account("Priority Test Account")
        );

        Job lowPriorityJob = jobRepository.save(
                new Job(
                        account,
                        "EMAIL",
                        "QUEUED",
                        Map.of("to", "low@example.com")
                )
        );

        Job highPriorityJob = jobRepository.save(
                new Job(
                        account,
                        "EMAIL",
                        "QUEUED",
                        Map.of("to", "high@example.com")
                )
        );

        Job futureJob = jobRepository.save(
                new Job(
                        account,
                        "EMAIL",
                        "QUEUED",
                        Map.of("to", "future@example.com")
                )
        );

        entityManager.flush();

        // LOW = 1, HIGH = 3.
        entityManager.createNativeQuery("""
                UPDATE jobs
                SET priority = 1
                WHERE id = :jobId
                """)
                .setParameter("jobId", lowPriorityJob.getId())
                .executeUpdate();

        entityManager.createNativeQuery("""
                UPDATE jobs
                SET priority = 3
                WHERE id = :jobId
                """)
                .setParameter("jobId", highPriorityJob.getId())
                .executeUpdate();

        // Make this job eligible only one hour from now.
        entityManager.createNativeQuery("""
                UPDATE jobs
                SET scheduled_for = :scheduledTime
                WHERE id = :jobId
                """)
                .setParameter(
                        "scheduledTime",
                        Instant.now().plus(Duration.ofHours(1))
                )
                .setParameter("jobId", futureJob.getId())
                .executeUpdate();

        entityManager.clear();

        List<Job> claimedJobs = jobClaimService.claimJobs(
                "worker-priority-test",
                5,
                Duration.ofMinutes(5)
        );

        entityManager.flush();
        entityManager.clear();

        assertThat(claimedJobs).hasSize(2);

        // HIGH priority should be claimed before LOW priority.
        assertThat(claimedJobs)
                .extracting(Job::getId)
                .containsExactly(
                        highPriorityJob.getId(),
                        lowPriorityJob.getId()
                );

        Job updatedFutureJob = jobRepository.findById(futureJob.getId())
                .orElseThrow();

        assertThat(updatedFutureJob.getStatus()).isEqualTo("QUEUED");
        assertThat(updatedFutureJob.getAttemptCount()).isZero();
    }
}
