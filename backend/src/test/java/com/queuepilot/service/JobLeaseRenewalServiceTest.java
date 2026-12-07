
package com.queuepilot.service;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.JobRepository;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;
import org.springframework.context.annotation.Import;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
@Import({
        JobClaimService.class,
        JobLeaseRenewalService.class
})
class JobLeaseRenewalServiceTest {

    @Autowired
    private JobLeaseRenewalService jobLeaseRenewalService;

    @Autowired
    private JobClaimService jobClaimService;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private EntityManager entityManager;

    private Job createClaimedJob() {
        Account account = accountRepository.save(
                new Account("Lease Renewal Test Account")
        );

        Job job = jobRepository.save(
                new Job(
                        account,
                        "EMAIL",
                        "QUEUED",
                        Map.of("to", "lease-test@example.com")
                )
        );

        entityManager.flush();
        entityManager.clear();

        Optional<Job> claimedJob = jobClaimService.claimJobById(
                job.getId(),
                "lease-renewal-worker",
                Duration.ofMinutes(5)
        );

        assertThat(claimedJob).isPresent();

        entityManager.flush();
        entityManager.clear();

        return jobRepository.findById(job.getId()).orElseThrow();
    }

    @Test
    void shouldRenewActiveJobLeaseAndPersistHeartbeat() {
        Job job = createClaimedJob();

        UUID claimToken = job.getClaimToken();
        Instant previousHeartbeat = job.getHeartbeatAt();
        Instant previousLeaseExpiry = job.getLeaseExpiresAt();

        boolean renewed = jobLeaseRenewalService.renewLease(
                job.getId(),
                claimToken,
                Duration.ofMinutes(5)
        );

        entityManager.flush();
        entityManager.clear();

        Job updatedJob = jobRepository.findById(job.getId())
                .orElseThrow();

        assertThat(renewed).isTrue();
        assertThat(updatedJob.getStatus()).isEqualTo("RUNNING");
        assertThat(updatedJob.getClaimToken()).isEqualTo(claimToken);
        assertThat(updatedJob.getHeartbeatAt()).isAfter(previousHeartbeat);
        assertThat(updatedJob.getLeaseExpiresAt())
                .isAfter(previousLeaseExpiry);
    }

    @Test
    void shouldRejectRenewalWhenLeaseHasExpired() {
        Job job = createClaimedJob();

        entityManager.createNativeQuery("""
                UPDATE jobs
                SET lease_expires_at = :expiredAt
                WHERE id = :jobId
                """)
                .setParameter(
                        "expiredAt",
                        Instant.now().minusSeconds(10)
                )
                .setParameter("jobId", job.getId())
                .executeUpdate();

        entityManager.flush();
        entityManager.clear();

        Job expiredJob = jobRepository.findById(job.getId())
                .orElseThrow();

        Instant previousHeartbeat = expiredJob.getHeartbeatAt();
        Instant previousLeaseExpiry = expiredJob.getLeaseExpiresAt();

        boolean renewed = jobLeaseRenewalService.renewLease(
                expiredJob.getId(),
                expiredJob.getClaimToken(),
                Duration.ofMinutes(5)
        );

        entityManager.flush();
        entityManager.clear();

        Job updatedJob = jobRepository.findById(job.getId())
                .orElseThrow();

        assertThat(renewed).isFalse();
        assertThat(updatedJob.getHeartbeatAt())
                .isEqualTo(previousHeartbeat);
        assertThat(updatedJob.getLeaseExpiresAt())
                .isEqualTo(previousLeaseExpiry);
    }

    @Test
    void shouldRejectRenewalWithIncorrectClaimToken() {
        Job job = createClaimedJob();

        Instant previousHeartbeat = job.getHeartbeatAt();
        Instant previousLeaseExpiry = job.getLeaseExpiresAt();

        boolean renewed = jobLeaseRenewalService.renewLease(
                job.getId(),
                UUID.randomUUID(),
                Duration.ofMinutes(5)
        );

        entityManager.flush();
        entityManager.clear();

        Job updatedJob = jobRepository.findById(job.getId())
                .orElseThrow();

        assertThat(renewed).isFalse();
        assertThat(updatedJob.getHeartbeatAt())
                .isEqualTo(previousHeartbeat);
        assertThat(updatedJob.getLeaseExpiresAt())
                .isEqualTo(previousLeaseExpiry);
    }

    @Test
    void shouldReturnFalseWhenJobDoesNotExist() {
        boolean renewed = jobLeaseRenewalService.renewLease(
                UUID.randomUUID(),
                UUID.randomUUID(),
                Duration.ofMinutes(5)
        );

        assertThat(renewed).isFalse();
    }
}
