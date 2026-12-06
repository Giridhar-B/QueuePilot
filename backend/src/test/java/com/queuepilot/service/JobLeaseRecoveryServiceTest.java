
package com.queuepilot.service;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.entity.JobAttempt;
import com.queuepilot.entity.OutboxEvent;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.JobAttemptRepository;
import com.queuepilot.repository.JobRepository;
import com.queuepilot.repository.OutboxEventRepository;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(JobLeaseRecoveryService.class)
class JobLeaseRecoveryServiceTest {

    @Autowired
    private JobLeaseRecoveryService jobLeaseRecoveryService;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private JobAttemptRepository jobAttemptRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private AccountRepository accountRepository;

    private JobAttempt createExpiredRunningAttempt(
            int maxAttempts,
            int attemptNumber
    ) {
        Account account = accountRepository.save(
                new Account("Lease Recovery Test Account")
        );

        Instant now = Instant.now();
        UUID claimToken = UUID.randomUUID();

        Job job = new Job(
                account,
                "EMAIL",
                "QUEUED",
                Map.of(
                        "to", "test@example.com",
                        "subject", "Lease recovery test",
                        "body", "Test message"
                ),
                2,
                null,
                maxAttempts,
                300,
                now
        );

        for (int i = 0; i < attemptNumber; i++) {
            job.claim(
                    "worker-test",
                    claimToken,
                    now.minusSeconds(600),
                    now.minusSeconds(300)
            );

            if (i < attemptNumber - 1) {
                // Complete this attempt as failed so the next one
                // can be claimed.
                job.markFailed(
                        claimToken,
                        "Previous attempt failed",
                        now.minusSeconds(500),
                        now.minusSeconds(400)
                );
            }
        }

        Job savedJob = jobRepository.saveAndFlush(job);

        JobAttempt attempt = new JobAttempt(
                savedJob,
                attemptNumber,
                "worker-test",
                claimToken,
                "RUNNING"
        );

        return jobAttemptRepository.saveAndFlush(attempt);
    }

    @Test
    void shouldRecoverExpiredLeaseAndScheduleRetry() {

        JobAttempt attempt = createExpiredRunningAttempt(3, 1);

        UUID jobId = attempt.getJob().getId();
        UUID attemptId = attempt.getId();

        int recoveredCount =
                jobLeaseRecoveryService.recoverExpiredLeases(10);

        Job updatedJob = jobRepository.findById(jobId)
                .orElseThrow();

        JobAttempt updatedAttempt =
                jobAttemptRepository.findById(attemptId)
                        .orElseThrow();

        List<OutboxEvent> events =
                outboxEventRepository.findAll();

        assertThat(recoveredCount).isEqualTo(1);

        assertThat(updatedJob.getStatus())
                .isEqualTo("RETRY_WAIT");

        assertThat(updatedJob.getLastError())
                .isEqualTo(
                        "Job execution lease expired before completion"
                );

        assertThat(updatedJob.getAvailableAt())
                .isAfter(Instant.now());

        assertThat(updatedJob.getClaimToken())
                .isNull();

        assertThat(updatedAttempt.getStatus())
                .isEqualTo("TIMED_OUT");

        assertThat(updatedAttempt.getErrorType())
                .isEqualTo("JobLeaseExpiredException");

        assertThat(updatedAttempt.getFinishedAt())
                .isNotNull();

        assertThat(updatedAttempt.getErrorDetails())
                .containsEntry(
                        "exceptionType",
                        "JobLeaseExpiredException"
                );

        assertThat(events).hasSize(1);

        OutboxEvent retryEvent = events.get(0);

        assertThat(retryEvent.getEventType())
                .isEqualTo("JOB_RETRY_SCHEDULED");

        assertThat(retryEvent.getPayload())
                .containsEntry("jobId", jobId.toString())
                .containsEntry("jobType", "EMAIL");

        assertThat(retryEvent.getAvailableAt())
                .isAfter(Instant.now());

        assertThat(retryEvent.getPublishedAt())
                .isNull();
    }

    @Test
    void shouldMarkJobFailedWhenAttemptsAreExhausted() {

        JobAttempt attempt = createExpiredRunningAttempt(1, 1);

        UUID jobId = attempt.getJob().getId();
        UUID attemptId = attempt.getId();

        int recoveredCount =
                jobLeaseRecoveryService.recoverExpiredLeases(10);

        Job updatedJob = jobRepository.findById(jobId)
                .orElseThrow();

        JobAttempt updatedAttempt =
                jobAttemptRepository.findById(attemptId)
                        .orElseThrow();

        assertThat(recoveredCount).isEqualTo(1);

        assertThat(updatedJob.getStatus())
                .isEqualTo("FAILED");

        assertThat(updatedJob.getCompletedAt())
                .isNotNull();

        assertThat(updatedJob.getClaimToken())
                .isNull();

        assertThat(updatedAttempt.getStatus())
                .isEqualTo("TIMED_OUT");

        assertThat(updatedAttempt.getFinishedAt())
                .isNotNull();

        assertThat(outboxEventRepository.findAll())
                .isEmpty();
    }

    @Test
    void shouldReturnZeroWhenNoExpiredLeasesExist() {

        int recoveredCount =
                jobLeaseRecoveryService.recoverExpiredLeases(10);

        assertThat(recoveredCount).isZero();

        assertThat(jobRepository.findAll()).isEmpty();

        assertThat(jobAttemptRepository.findAll()).isEmpty();

        assertThat(outboxEventRepository.findAll()).isEmpty();
    }

    @Test
    void shouldRejectInvalidBatchSize() {

        org.assertj.core.api.Assertions.assertThatThrownBy(
                () -> jobLeaseRecoveryService.recoverExpiredLeases(0)
        )
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessage("Batch size must be greater than zero");
    }
}
