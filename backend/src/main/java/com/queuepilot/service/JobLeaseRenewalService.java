package com.queuepilot.service;

import com.queuepilot.entity.Job;
import com.queuepilot.repository.JobRepository;

import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Duration;
import java.time.Instant;
import java.util.UUID;

@Service
public class JobLeaseRenewalService {

    private final JobRepository jobRepository;

    public JobLeaseRenewalService(JobRepository jobRepository) {
        this.jobRepository = jobRepository;
    }

    @Transactional
    public boolean renewLease(
            UUID jobId,
            UUID claimToken,
            Duration leaseDuration
    ) {
        if (jobId == null || claimToken == null) {
            throw new IllegalArgumentException(
                    "Job ID and claim token must not be null"
            );
        }

        if (leaseDuration == null || leaseDuration.isZero()
                || leaseDuration.isNegative()) {
            throw new IllegalArgumentException(
                    "Lease duration must be positive"
            );
        }

        Job job = jobRepository.findByIdForUpdate(jobId)
                .orElse(null);

        if (job == null) {
            return false;
        }

        Instant now = Instant.now();

        if (!"RUNNING".equals(job.getStatus())
                || !claimToken.equals(job.getClaimToken())
                || job.getLeaseExpiresAt() == null
                || !job.getLeaseExpiresAt().isAfter(now)) {
            return false;
        }

        job.renewLease(
                claimToken,
                now,
                now.plus(leaseDuration)
        );

        return true;
    }
}