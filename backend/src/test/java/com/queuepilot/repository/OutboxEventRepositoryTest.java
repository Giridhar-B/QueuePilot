package com.queuepilot.repository;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.entity.OutboxEvent;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;

import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class OutboxEventRepositoryTest {

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private OutboxEventRepository outboxEventRepository;

    @Autowired
    private EntityManager entityManager;

    @Test
    void shouldSaveAndRetrieveOutboxEvent() {

        // Create and save an account
        Account account = new Account("QueuePilot Test");
        Account savedAccount = accountRepository.save(account);

        // Create and save a job
        Job job = new Job(
                savedAccount,
                "EMAIL",
                "QUEUED",
                Map.of("to", "test@example.com")
        );

        Job savedJob = jobRepository.save(job);

        // Create an outbox event for the job
        Map<String, Object> eventPayload = Map.of(
                "jobId", savedJob.getId().toString(),
                "eventType", "JOB_QUEUED"
        );

        OutboxEvent event = new OutboxEvent(
                savedJob,
                "JOB_QUEUED",
                eventPayload
        );

        OutboxEvent savedEvent = outboxEventRepository.save(event);

        // Flush and clear to verify data is retrieved from PostgreSQL
        entityManager.flush();
        entityManager.clear();

        // Retrieve the event
        OutboxEvent retrievedEvent = outboxEventRepository
                .findById(savedEvent.getId())
                .orElseThrow();

        // Verify persisted fields
        assertNotNull(retrievedEvent.getId());
        assertEquals("JOB_QUEUED", retrievedEvent.getEventType());
        assertEquals(savedJob.getId(), retrievedEvent.getJob().getId());

        // Verify JSONB payload
        assertEquals(
                savedJob.getId().toString(),
                retrievedEvent.getPayload().get("jobId")
        );
        assertEquals(
                "JOB_QUEUED",
                retrievedEvent.getPayload().get("eventType")
        );

        // Verify default and lifecycle-managed fields
        assertNotNull(retrievedEvent.getCreatedAt());
        assertEquals(0, retrievedEvent.getPublishAttempts());

        // Verify fields that should initially be null
        assertNull(retrievedEvent.getPublishedAt());
        assertNull(retrievedEvent.getLeaseOwner());
        assertNull(retrievedEvent.getLeaseExpiresAt());
        assertNull(retrievedEvent.getLastAttemptAt());
        assertNull(retrievedEvent.getLastError());
    }
}