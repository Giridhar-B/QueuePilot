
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
import java.util.Optional;
import java.util.UUID;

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
    void shouldMarkJobsAsDeadWhenAttemptsAreExhausted() {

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

        assertThat(updatedJob.getStatus()).isEqualTo("DEAD");
        assertThat(updatedJob.getAttemptCount()).isEqualTo(3);

        String lastError = (String) entityManager.createNativeQuery("""
                SELECT last_error
                FROM jobs
                WHERE id = :jobId
                """)
                .setParameter("jobId", job.getId())
                .getSingleResult();

        assertThat(lastError).isEqualTo("Maximum attempts exhausted");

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

    @Test
    void shouldClaimSpecificEligibleJobAndCreateAttemptHistory() {

        Account account = accountRepository.save(
                new Account("Specific Job Claim Test Account")
        );

        Job job = jobRepository.save(
                new Job(
                        account,
                        "EMAIL",
                        "QUEUED",
                        Map.of("to", "specific@example.com")
                )
        );

        entityManager.flush();
        entityManager.clear();

        Optional<Job> claimedJobOptional = jobClaimService.claimJobById(
                job.getId(),
                "worker-specific",
                Duration.ofMinutes(5)
        );

        assertThat(claimedJobOptional).isPresent();

        entityManager.flush();
        entityManager.clear();

        Job claimedJob = jobRepository.findById(job.getId())
                .orElseThrow();

        assertThat(claimedJob.getStatus()).isEqualTo("RUNNING");
        assertThat(claimedJob.getAttemptCount()).isEqualTo(1);
        assertThat(claimedJob.getWorkerId()).isEqualTo("worker-specific");
        assertThat(claimedJob.getClaimToken()).isNotNull();
        assertThat(claimedJob.getLeaseExpiresAt())
                .isAfter(claimedJob.getClaimedAt());

        List<JobAttempt> attempts = jobAttemptRepository.findAll();

        assertThat(attempts).hasSize(1);
        assertThat(attempts.get(0).getJob().getId()).isEqualTo(job.getId());
        assertThat(attempts.get(0).getAttemptNumber()).isEqualTo(1);
        assertThat(attempts.get(0).getStatus()).isEqualTo("RUNNING");
        assertThat(attempts.get(0).getClaimToken())
                .isEqualTo(claimedJob.getClaimToken());
    }

    @Test
    void shouldNotClaimJobThatIsAlreadyRunning() {

        Account account = accountRepository.save(
                new Account("Already Running Job Test Account")
        );

        Job job = jobRepository.save(
                new Job(
                        account,
                        "EMAIL",
                        "QUEUED",
                        Map.of("to", "running@example.com")
                )
        );

        entityManager.flush();
        entityManager.clear();

        Optional<Job> firstClaim = jobClaimService.claimJobById(
                job.getId(),
                "worker-first",
                Duration.ofMinutes(5)
        );

        assertThat(firstClaim).isPresent();

        entityManager.flush();
        entityManager.clear();

        Optional<Job> secondClaim = jobClaimService.claimJobById(
                job.getId(),
                "worker-second",
                Duration.ofMinutes(5)
        );

        assertThat(secondClaim).isEmpty();

        entityManager.flush();
        entityManager.clear();

        Job persistedJob = jobRepository.findById(job.getId())
                .orElseThrow();

        assertThat(persistedJob.getStatus()).isEqualTo("RUNNING");
        assertThat(persistedJob.getAttemptCount()).isEqualTo(1);
        assertThat(persistedJob.getWorkerId()).isEqualTo("worker-first");

        assertThat(jobAttemptRepository.findAll()).hasSize(1);
    }

    @Test
    void shouldReturnEmptyWhenSpecificJobDoesNotExist() {

        Optional<Job> result = jobClaimService.claimJobById(
                UUID.randomUUID(),
                "worker-missing",
                Duration.ofMinutes(5)
        );

        assertThat(result).isEmpty();
        assertThat(jobAttemptRepository.findAll()).isEmpty();
    }
}
