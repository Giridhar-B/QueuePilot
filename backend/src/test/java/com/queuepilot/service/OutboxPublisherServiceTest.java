
package com.queuepilot.service;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.entity.OutboxEvent;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.JobRepository;
import com.queuepilot.repository.OutboxEventRepository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.annotation.Transactional;

import java.time.Instant;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Transactional
class OutboxPublisherServiceTest {

    @Autowired
    private OutboxPublisherService outboxPublisherService;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Test
    void shouldClaimPendingEventsAndAssignLease() {

        Account account = accountRepository.save(
                new Account("Outbox Test Account")
        );

        Job job = jobRepository.save(
                new Job(
                        account,
                        "EMAIL",
                        "QUEUED",
                        Map.of("to", "test@example.com")
                )
        );

        OutboxEvent event = outboxEventRepository.save(
                new OutboxEvent(
                        job,
                        "JOB_SUBMITTED",
                        Map.of("jobId", job.getId().toString())
                )
        );

        List<OutboxEvent> claimedEvents =
                outboxPublisherService.claimPendingEvents();

        assertThat(claimedEvents).hasSize(1);

        OutboxEvent claimedEvent = claimedEvents.get(0);

        assertThat(claimedEvent.getId()).isEqualTo(event.getId());
        assertThat(claimedEvent.getLeaseOwner()).isNotBlank();
        assertThat(claimedEvent.getLeaseExpiresAt()).isAfter(Instant.now());
        assertThat(claimedEvent.getLastAttemptAt()).isNotNull();
        assertThat(claimedEvent.getPublishAttempts()).isEqualTo(1);
        assertThat(claimedEvent.getPublishedAt()).isNull();
    }

    @Test
    void shouldNotClaimAnEventThatAlreadyHasAnActiveLease() {

        Account account = accountRepository.save(
                new Account("Outbox Lease Test Account")
        );

        Job job = jobRepository.save(
                new Job(
                        account,
                        "EMAIL",
                        "QUEUED",
                        Map.of("to", "lease@example.com")
                )
        );

        outboxEventRepository.save(
                new OutboxEvent(
                        job,
                        "JOB_SUBMITTED",
                        Map.of("jobId", job.getId().toString())
                )
        );

        List<OutboxEvent> firstClaim =
                outboxPublisherService.claimPendingEvents();

        assertThat(firstClaim).hasSize(1);

        List<OutboxEvent> secondClaim =
                outboxPublisherService.claimPendingEvents();

        assertThat(secondClaim).isEmpty();
    }
}
