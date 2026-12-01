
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
        if (workerId == null || workerId.isBlank()) {
            throw new IllegalArgumentException("Worker ID is required");
        }

        if (batchSize <= 0) {
            throw new IllegalArgumentException("Batch size must be positive");
        }

        if (leaseDuration == null || leaseDuration.isZero()
                || leaseDuration.isNegative()) {
            throw new IllegalArgumentException(
                    "Lease duration must be positive"
            );
        }

        Instant now = Instant.now();
        jobRepository.failExhaustedJobs(now);
        
        Instant leaseExpiresAt = now.plus(leaseDuration);

        List<Job> jobs = jobRepository.findJobsToClaim(now, batchSize);

        for (Job job : jobs) {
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

        return jobs;
    }
}
