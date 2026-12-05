
package com.queuepilot.service;

import com.queuepilot.entity.Job;
import com.queuepilot.entity.JobAttempt;
import com.queuepilot.repository.JobAttemptRepository;
import com.queuepilot.repository.JobRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

@Service
public class JobClaimService {

    private final JobRepository jobRepository;
    private final JobAttemptRepository jobAttemptRepository;

    public JobClaimService(
            JobRepository jobRepository,
            JobAttemptRepository jobAttemptRepository
    ) {
        this.jobRepository = jobRepository;
        this.jobAttemptRepository = jobAttemptRepository;
    }

    @Transactional
    public List<Job> claimJobs(
            String workerId,
            int batchSize,
            Duration leaseDuration
    ) {
        validateWorkerId(workerId);
        validateLeaseDuration(leaseDuration);

        if (batchSize <= 0) {
            throw new IllegalArgumentException("Batch size must be positive");
        }

        Instant now = Instant.now();
        jobRepository.failExhaustedJobs(now);

        Instant leaseExpiresAt = now.plus(leaseDuration);

        List<Job> jobs = jobRepository.findJobsToClaim(now, batchSize);

        for (Job job : jobs) {
            createClaim(job, workerId, now, leaseExpiresAt);
        }

        return jobs;
    }

    @Transactional
    public Optional<Job> claimJobById(
            UUID jobId,
            String workerId,
            Duration leaseDuration
    ) {
        if (jobId == null) {
            throw new IllegalArgumentException("Job ID is required");
        }

        validateWorkerId(workerId);
        validateLeaseDuration(leaseDuration);

        Instant now = Instant.now();

        jobRepository.failExhaustedJobs(now);

        Optional<Job> optionalJob =
                jobRepository.findJobToClaimById(jobId, now);

        if (optionalJob.isEmpty()) {
            return Optional.empty();
        }

        Job job = optionalJob.get();

        createClaim(
                job,
                workerId,
                now,
                now.plus(leaseDuration)
        );

        return Optional.of(job);
    }

    private void createClaim(
            Job job,
            String workerId,
            Instant now,
            Instant leaseExpiresAt
    ) {
        UUID claimToken = UUID.randomUUID();

        job.claim(
                workerId,
                claimToken,
                now,
                leaseExpiresAt
        );

        JobAttempt attempt = new JobAttempt(
                job,
                job.getAttemptCount(),
                workerId,
                claimToken,
                "RUNNING"
        );

        jobAttemptRepository.save(attempt);
    }

    private void validateWorkerId(String workerId) {
        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("Worker ID is required");
        }
    }

    private void validateLeaseDuration(Duration leaseDuration) {
        if (leaseDuration == null
                || leaseDuration.isZero()
                || leaseDuration.isNegative()) {
            throw new IllegalArgumentException(
                    "Lease duration must be positive"
            );
        }
    }
}
