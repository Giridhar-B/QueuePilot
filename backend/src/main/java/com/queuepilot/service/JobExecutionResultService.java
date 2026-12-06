package com.queuepilot.service;

import com.queuepilot.entity.Job;
import com.queuepilot.entity.JobAttempt;
import com.queuepilot.entity.OutboxEvent;
import com.queuepilot.repository.JobAttemptRepository;
import com.queuepilot.repository.JobRepository;
import com.queuepilot.repository.OutboxEventRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.queuepilot.exception.NonRetryableJobException;
import com.queuepilot.exception.RetryableJobException;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

@Service
public class JobExecutionResultService {

    private static final long INITIAL_RETRY_DELAY_SECONDS = 5;
    private static final long MAX_RETRY_DELAY_SECONDS = 300;

    private final JobRepository jobRepository;
    private final JobAttemptRepository jobAttemptRepository;
    private final OutboxEventRepository outboxEventRepository;

    public JobExecutionResultService(
            JobRepository jobRepository,
            JobAttemptRepository jobAttemptRepository,
            OutboxEventRepository outboxEventRepository
    ) {
        this.jobRepository = jobRepository;
        this.jobAttemptRepository = jobAttemptRepository;
        this.outboxEventRepository = outboxEventRepository;
    }

    @Transactional
    public void markSucceeded(
            UUID jobId,
            UUID claimToken,
            Map<String, Object> result
    ) {
        Job job = findLockedJob(jobId);
        JobAttempt attempt = findAttempt(jobId, claimToken);

        Instant completedAt = Instant.now();

        job.markSucceeded(claimToken, result, completedAt);
        attempt.markSucceeded(completedAt);
    }

    @Transactional
    public void markFailed(
            UUID jobId,
            UUID claimToken,
            Exception exception
    ) {
        if (exception == null) {
            throw new IllegalArgumentException(
                    "Execution exception must not be null"
            );
        }

        Job job = findLockedJob(jobId);
        JobAttempt attempt = findAttempt(jobId, claimToken);

        Instant failedAt = Instant.now();

        String errorMessage = exception.getMessage();

        if (errorMessage == null || errorMessage.isBlank()) {
            errorMessage = "Job execution failed";
        }

        String errorType = exception.getClass().getSimpleName();

        Map<String, Object> errorDetails = Map.of(
                "exceptionType", exception.getClass().getName(),
                "message", errorMessage
        );

        Instant retryAt = null;

        boolean retryAllowed =
                !(exception instanceof NonRetryableJobException);

        if (retryAllowed
                && job.getAttemptCount() < job.getMaxAttempts()) {

        long delaySeconds = calculateRetryDelaySeconds(
                job.getAttemptCount()
        );

        retryAt = failedAt.plusSeconds(delaySeconds);
        }

        job.markFailed(claimToken, errorMessage, failedAt, retryAt);

        attempt.markFailed(
                errorMessage,
                errorType,
                errorDetails,
                failedAt
        );

        if (retryAt != null) {
            Map<String, Object> payload = Map.of(
                    "jobId", job.getId().toString(),
                    "jobType", job.getJobType()
            );

            outboxEventRepository.save(
                    new OutboxEvent(
                            job,
                            "JOB_RETRY_SCHEDULED",
                            payload,
                            retryAt
                    )
            );
        }
    }

    private Job findLockedJob(UUID jobId) {
        if (jobId == null) {
            throw new IllegalArgumentException("Job ID is required");
        }

        return jobRepository.findByIdForUpdate(jobId)
                .orElseThrow(() -> new IllegalStateException(
                        "Job not found: " + jobId
                ));
    }

    private JobAttempt findAttempt(UUID jobId, UUID claimToken) {
        if (claimToken == null) {
            throw new IllegalArgumentException(
                    "Claim token is required"
            );
        }

        return jobAttemptRepository
                .findByJob_IdAndClaimToken(jobId, claimToken)
                .orElseThrow(() -> new IllegalStateException(
                        "Job attempt not found for the active claim"
                ));
    }

    private long calculateRetryDelaySeconds(int attemptNumber) {
        int exponent = Math.min(
                Math.max(attemptNumber - 1, 0),
                6
        );

        long delay = INITIAL_RETRY_DELAY_SECONDS * (1L << exponent);

        return Math.min(delay, MAX_RETRY_DELAY_SECONDS);
    }
}
