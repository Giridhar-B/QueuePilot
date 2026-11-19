package com.queuepilot.repository;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.entity.JobAttempt;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.data.jpa.test.autoconfigure.DataJpaTest;
import org.springframework.boot.jdbc.test.autoconfigure.AutoConfigureTestDatabase;

import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@DataJpaTest
@AutoConfigureTestDatabase(replace = AutoConfigureTestDatabase.Replace.NONE)
class JobAttemptRepositoryTest {

    @Autowired
    private JobAttemptRepository jobAttemptRepository;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Test
    void shouldSaveAndRetrieveJobAttempt() {

        // Create and save an account
        Account account = new Account("Job Attempt Test Account");
        Account savedAccount = accountRepository.save(account);

        // Create and save a job
        Job job = new Job(
                savedAccount,
                "EMAIL",
                "RUNNING",
                Map.of("to", "test@example.com")
        );

        Job savedJob = jobRepository.save(job);

        // Create a job attempt
        UUID claimToken = UUID.randomUUID();

        JobAttempt attempt = new JobAttempt(
                savedJob,
                1,
                "worker-1",
                claimToken,
                "RUNNING"
        );

        // Save the attempt
        JobAttempt savedAttempt = jobAttemptRepository.save(attempt);

        UUID attemptId = savedAttempt.getId();

        assertThat(attemptId).isNotNull();

        // Retrieve the attempt
        JobAttempt retrievedAttempt =
                jobAttemptRepository.findById(attemptId).orElseThrow();

        // Verify attempt details
        assertThat(retrievedAttempt.getId()).isEqualTo(attemptId);
        assertThat(retrievedAttempt.getAttemptNumber()).isEqualTo(1);
        assertThat(retrievedAttempt.getWorkerId()).isEqualTo("worker-1");
        assertThat(retrievedAttempt.getClaimToken()).isEqualTo(claimToken);
        assertThat(retrievedAttempt.getStatus()).isEqualTo("RUNNING");

        // Verify job relationship
        assertThat(retrievedAttempt.getJob().getId())
                .isEqualTo(savedJob.getId());

        // Verify automatic timestamp
        assertThat(retrievedAttempt.getStartedAt()).isNotNull();

        // Verify optional fields are initially null
        assertThat(retrievedAttempt.getFinishedAt()).isNull();
        assertThat(retrievedAttempt.getDurationMs()).isNull();
        assertThat(retrievedAttempt.getErrorMessage()).isNull();
        assertThat(retrievedAttempt.getErrorType()).isNull();
        assertThat(retrievedAttempt.getErrorDetails()).isNull();
    }
}
