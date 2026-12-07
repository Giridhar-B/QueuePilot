
package com.queuepilot.repository;

import com.queuepilot.entity.JobAttempt;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.Optional;
import java.util.UUID;

public interface JobAttemptRepository extends JpaRepository<JobAttempt, UUID> {

    Optional<JobAttempt> findByJob_IdAndClaimToken(
            UUID jobId,
            UUID claimToken
    );

    Optional<JobAttempt> findFirstByJob_IdOrderByAttemptNumberDesc(
            UUID jobId
    );
    
}
