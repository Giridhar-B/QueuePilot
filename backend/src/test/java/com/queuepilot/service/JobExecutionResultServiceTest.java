
package com.queuepilot.service;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.entity.JobAttempt;
import com.queuepilot.exception.NonRetryableJobException;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.JobAttemptRepository;
import com.queuepilot.repository.JobRepository;

import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import(JobExecutionResultService.class)
class JobExecutionResultServiceTest {

    @Autowired
    private JobExecutionResultService jobExecutionResultService;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private JobAttemptRepository jobAttemptRepository;

    @Autowired
    private AccountRepository accountRepository;

    private JobAttempt createRunningAttempt(
            int maxAttempts,
            UUID claimToken
    ) {
        Account account = accountRepository.save(
                new Account("Execution Result Test Account")
        );

        Instant now = Instant.now();

        Job job = new Job(
                account,
                "EMAIL",
                "QUEUED",
                Map.of(
                        "to", "test@example.com",
                        "subject", "Test",
                        "body", "Test message"
                ),
                2,
                null,
                maxAttempts,
                300,
                now
        );

        job.claim(
                "worker-test",
                claimToken,
                now,
                now.plusSeconds(300)
        );

        Job savedJob = jobRepository.saveAndFlush(job);

        JobAttempt attempt = new JobAttempt(
                savedJob,
                1,
                "worker-test",
                claimToken,
                "RUNNING"
        );

        return jobAttemptRepository.saveAndFlush(attempt);
    }

    @Test
    void shouldMarkJobAndAttemptAsSucceeded() {

        UUID claimToken = UUID.randomUUID();

        JobAttempt attempt = createRunningAttempt(
                3,
                claimToken
        );

        UUID jobId = attempt.getJob().getId();
        UUID attemptId = attempt.getId();

        Map<String, Object> result = Map.of(
                "status", "ACCEPTED",
                "message", "Job executed successfully"
        );

        jobExecutionResultService.markSucceeded(
                jobId,
                claimToken,
                result
        );

        Job updatedJob = jobRepository.findById(jobId)
                .orElseThrow();

        JobAttempt updatedAttempt =
                jobAttemptRepository.findById(attemptId)
                        .orElseThrow();

        assertThat(updatedJob.getStatus())
                .isEqualTo("SUCCEEDED");

        assertThat(updatedJob.getResult())
                .isEqualTo(result);

        assertThat(updatedJob.getCompletedAt())
                .isNotNull();

        assertThat(updatedJob.getClaimToken())
                .isNull();

        assertThat(updatedAttempt.getStatus())
                .isEqualTo("SUCCEEDED");

        assertThat(updatedAttempt.getFinishedAt())
                .isNotNull();

        assertThat(updatedAttempt.getDurationMs())
                .isNotNull();

        assertThat(updatedAttempt.getErrorMessage())
                .isNull();
    }

    @Test
    void shouldMoveJobToRetryWaitWhenExecutionFails() {

        UUID claimToken = UUID.randomUUID();

        JobAttempt attempt = createRunningAttempt(
                3,
                claimToken
        );

        UUID jobId = attempt.getJob().getId();
        UUID attemptId = attempt.getId();

        RuntimeException exception = new RuntimeException(
                "Temporary email provider failure"
        );

        jobExecutionResultService.markFailed(
                jobId,
                claimToken,
                exception
        );

        Job updatedJob = jobRepository.findById(jobId)
                .orElseThrow();

        JobAttempt updatedAttempt =
                jobAttemptRepository.findById(attemptId)
                        .orElseThrow();

        assertThat(updatedJob.getStatus())
                .isEqualTo("RETRY_WAIT");

        assertThat(updatedJob.getLastError())
                .isEqualTo("Temporary email provider failure");

        assertThat(updatedJob.getAvailableAt())
                .isAfter(Instant.now());

        assertThat(updatedJob.getClaimToken())
                .isNull();

        assertThat(updatedAttempt.getStatus())
                .isEqualTo("FAILED");

        assertThat(updatedAttempt.getErrorMessage())
                .isEqualTo("Temporary email provider failure");

        assertThat(updatedAttempt.getErrorType())
                .isEqualTo("RuntimeException");

        assertThat(updatedAttempt.getErrorDetails())
                .containsEntry(
                        "exceptionType",
                        RuntimeException.class.getName()
                );
    }

    @Test
    void shouldMarkJobPermanentlyFailedWhenAttemptsAreExhausted() {

        UUID claimToken = UUID.randomUUID();

        JobAttempt attempt = createRunningAttempt(
                1,
                claimToken
        );

        UUID jobId = attempt.getJob().getId();

        jobExecutionResultService.markFailed(
                jobId,
                claimToken,
                new RuntimeException("Permanent execution failure")
        );

        Job updatedJob = jobRepository.findById(jobId)
                .orElseThrow();

        assertThat(updatedJob.getStatus())
                .isEqualTo("FAILED");

        assertThat(updatedJob.getCompletedAt())
                .isNotNull();

        assertThat(updatedJob.getClaimToken())
                .isNull();
    }

    @Test
    void shouldNotRetryWhenFailureIsNonRetryable() {

        UUID claimToken = UUID.randomUUID();

        JobAttempt attempt = createRunningAttempt(
                3,
                claimToken
        );

        UUID jobId = attempt.getJob().getId();
        UUID attemptId = attempt.getId();

        NonRetryableJobException exception =
                new NonRetryableJobException("Invalid webhook URL");

        jobExecutionResultService.markFailed(
                jobId,
                claimToken,
                exception
        );

        Job updatedJob = jobRepository.findById(jobId)
                .orElseThrow();

        JobAttempt updatedAttempt =
                jobAttemptRepository.findById(attemptId)
                        .orElseThrow();

        assertThat(updatedJob.getStatus())
                .isEqualTo("FAILED");

        assertThat(updatedJob.getCompletedAt())
                .isNotNull();

        assertThat(updatedJob.getClaimToken())
                .isNull();

        assertThat(updatedJob.getLastError())
                .isEqualTo("Invalid webhook URL");

        assertThat(updatedAttempt.getStatus())
                .isEqualTo("FAILED");

        assertThat(updatedAttempt.getErrorMessage())
                .isEqualTo("Invalid webhook URL");

        assertThat(updatedAttempt.getErrorType())
                .isEqualTo("NonRetryableJobException");
    }
}
