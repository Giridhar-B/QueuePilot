
package com.queuepilot.repository;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;

import jakarta.persistence.EntityManager;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class JobRepositoryTest {

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private EntityManager entityManager;

    @Test
    void shouldSaveAndRetrieveJob() {

        // Create and save an account
        Account account = new Account("Job Test Account");
        Account savedAccount = accountRepository.save(account);

        // Create a job payload
        Map<String, Object> payload = Map.of(
                "to", "test@example.com",
                "subject", "QueuePilot Test Email",
                "body", "This is a test job"
        );

        // Create and save a job
        Job job = new Job(
                savedAccount,
                "EMAIL",
                "QUEUED",
                payload
        );

        Job savedJob = jobRepository.save(job);

        // Force SQL execution and clear the persistence context
        entityManager.flush();
        entityManager.clear();

        // Retrieve the job from PostgreSQL using its generated ID
        UUID jobId = savedJob.getId();

        assertThat(jobId).isNotNull();

        Job retrievedJob = jobRepository.findById(jobId).orElseThrow();

        // Verify job details
        assertThat(retrievedJob.getId()).isEqualTo(jobId);
        assertThat(retrievedJob.getJobType()).isEqualTo("EMAIL");
        assertThat(retrievedJob.getStatus()).isEqualTo("QUEUED");
        assertThat(retrievedJob.getAccount().getId())
                .isEqualTo(savedAccount.getId());

        // Verify default values
        assertThat(retrievedJob.getPriority()).isEqualTo(2);
        assertThat(retrievedJob.getAttemptCount()).isEqualTo(0);
        assertThat(retrievedJob.getMaxAttempts()).isEqualTo(3);

        // Verify JSONB payload
        assertThat(retrievedJob.getPayload())
                .containsEntry("to", "test@example.com")
                .containsEntry("subject", "QueuePilot Test Email")
                .containsEntry("body", "This is a test job");

        // Verify automatic timestamps
        assertThat(retrievedJob.getCreatedAt()).isNotNull();
        assertThat(retrievedJob.getUpdatedAt()).isNotNull();
        assertThat(retrievedJob.getAvailableAt()).isNotNull();
    }
}
