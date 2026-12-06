
package com.queuepilot.service;

import com.queuepilot.entity.Job;
import com.queuepilot.entity.JobAttempt;
import com.queuepilot.entity.OutboxEvent;
import com.queuepilot.repository.JobAttemptRepository;
import com.queuepilot.repository.JobRepository;
import com.queuepilot.repository.OutboxEventRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;

@Service
public class JobLeaseRecoveryService {

    private static final long INITIAL_RETRY_DELAY_SECONDS = 5;
    private static final long MAX_RETRY_DELAY_SECONDS = 300;

    private static final String TIMEOUT_ERROR_MESSAGE =
            "Job execution lease expired before completion";

    private final JobRepository jobRepository;
    private final JobAttemptRepository jobAttemptRepository;
    private final OutboxEventRepository outboxEventRepository;

    public JobLeaseRecoveryService(
            JobRepository jobRepository,
            JobAttemptRepository jobAttemptRepository,
            OutboxEventRepository outboxEventRepository
    ) {
        this.jobRepository = jobRepository;
        this.jobAttemptRepository = jobAttemptRepository;
        this.outboxEventRepository = outboxEventRepository;
    }

    @Transactional
    public int recoverExpiredLeases(int batchSize) {
        if (batchSize <= 0) {
            throw new IllegalArgumentException(
                    "Batch size must be greater than zero"
            );
        }

        Instant now = Instant.now();

        List<Job> expiredJobs =
                jobRepository.findExpiredRunningJobs(now, batchSize);

        int recoveredCount = 0;

        for (Job job : expiredJobs) {
            recoverJob(job, now);
            recoveredCount++;
        }

        return recoveredCount;
    }

    private void recoverJob(Job job, Instant recoveredAt) {
        UUID claimToken = job.getClaimToken();

        if (claimToken == null) {
            throw new IllegalStateException(
                    "Expired running job has no claim token: "
                            + job.getId()
            );
        }

        JobAttempt attempt = jobAttemptRepository
                .findByJob_IdAndClaimToken(job.getId(), claimToken)
                .orElseThrow(() -> new IllegalStateException(
                        "Job attempt not found for expired claim: "
                                + job.getId()
                ));

        String errorMessage = TIMEOUT_ERROR_MESSAGE;

        Map<String, Object> errorDetails = Map.of(
                "exceptionType", "JobLeaseExpiredException",
                "message", errorMessage,
                "jobId", job.getId().toString(),
                "claimToken", claimToken.toString()
        );

        Instant retryAt = null;

        if (job.getAttemptCount() < job.getMaxAttempts()) {
            long delaySeconds = calculateRetryDelaySeconds(
                    job.getAttemptCount()
            );

            retryAt = recoveredAt.plusSeconds(delaySeconds);
        }

        // Mark the current attempt as timed out.
        attempt.markTimedOut(
                errorMessage,
                errorDetails,
                recoveredAt
        );

        // Move the job to RETRY_WAIT or FAILED.
        job.markFailed(
                claimToken,
                errorMessage,
                recoveredAt,
                retryAt
        );

        // Publish a delayed retry event when another attempt is allowed.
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

    private long calculateRetryDelaySeconds(int attemptNumber) {
        int exponent = Math.min(
                Math.max(attemptNumber - 1, 0),
                6
        );

        long delay = INITIAL_RETRY_DELAY_SECONDS * (1L << exponent);

        return Math.min(delay, MAX_RETRY_DELAY_SECONDS);
    }
}
