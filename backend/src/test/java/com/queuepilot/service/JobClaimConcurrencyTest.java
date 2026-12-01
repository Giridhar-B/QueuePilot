
package com.queuepilot.service;

import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.entity.JobAttempt;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.JobAttemptRepository;
import com.queuepilot.repository.JobRepository;

import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
class JobClaimConcurrencyTest {

    @Autowired
    private JobClaimService jobClaimService;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private JobAttemptRepository jobAttemptRepository;

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private TransactionTemplate transactionTemplate;

    @Test
    void shouldSkipJobLockedByAnotherWorker() throws Exception {

        // Create two eligible jobs and commit them before testing.
        List<UUID> setupIds = transactionTemplate.execute(status -> {
            Account account = accountRepository.save(
                    new Account("Concurrency Test Account")
            );

            Job firstJob = jobRepository.save(
                    new Job(
                            account,
                            "EMAIL",
                            "QUEUED",
                            Map.of("to", "first@example.com")
                    )
            );

            Job secondJob = jobRepository.save(
                    new Job(
                            account,
                            "EMAIL",
                            "QUEUED",
                            Map.of("to", "second@example.com")
                    )
            );

            return List.of(
                    account.getId(),
                    firstJob.getId(),
                    secondJob.getId()
            );
        });

        UUID accountId = setupIds.get(0);
        List<UUID> jobIds = setupIds.subList(1, 3);

        CountDownLatch firstTransactionLocked = new CountDownLatch(1);
        CountDownLatch releaseFirstTransaction = new CountDownLatch(1);

        AtomicReference<UUID> lockedJobId = new AtomicReference<>();

        ExecutorService executor = Executors.newFixedThreadPool(2);

        try {
            // Worker 1: lock one eligible job and keep the transaction open.
            Future<UUID> firstWorker = executor.submit(() ->
                    transactionTemplate.execute(status -> {

                        List<Job> lockedJobs =
                                jobRepository.findJobsToClaim(
                                        Instant.now(),
                                        1
                                );

                        if (lockedJobs.size() != 1) {
                            throw new IllegalStateException(
                                    "Expected to lock exactly one job"
                            );
                        }

                        UUID id = lockedJobs.get(0).getId();
                        lockedJobId.set(id);

                        firstTransactionLocked.countDown();

                        try {
                            if (!releaseFirstTransaction.await(
                                    10,
                                    TimeUnit.SECONDS
                            )) {
                                throw new IllegalStateException(
                                        "Timed out waiting to release database lock"
                                );
                            }
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(
                                    "Worker 1 was interrupted",
                                    e
                            );
                        }

                        return id;
                    })
            );

            // Ensure Worker 1 has acquired its database lock.
            assertThat(
                    firstTransactionLocked.await(10, TimeUnit.SECONDS)
            ).isTrue();

            // Worker 2: claim one job while Worker 1 still holds its lock.
            Future<List<Job>> secondWorker = executor.submit(() ->
                    jobClaimService.claimJobs(
                            "worker-2",
                            1,
                            Duration.ofMinutes(5)
                    )
            );

            List<Job> claimedJobs = secondWorker.get(
                    5,
                    TimeUnit.SECONDS
            );

            assertThat(claimedJobs).hasSize(1);

            // Worker 2 must have claimed a different job.
            assertThat(claimedJobs.get(0).getId())
                    .isNotEqualTo(lockedJobId.get());

            assertThat(claimedJobs.get(0).getWorkerId())
                    .isEqualTo("worker-2");

            assertThat(claimedJobs.get(0).getStatus())
                    .isEqualTo("RUNNING");

        } finally {
            // Release Worker 1 so its transaction can finish.
            releaseFirstTransaction.countDown();

            executor.shutdown();

            assertThat(
                    executor.awaitTermination(10, TimeUnit.SECONDS)
            ).isTrue();

            // Remove test records.
            transactionTemplate.executeWithoutResult(status -> {
                List<JobAttempt> attempts = jobAttemptRepository.findAll()
                        .stream()
                        .filter(attempt ->
                                jobIds.contains(attempt.getJob().getId())
                        )
                        .toList();

                jobAttemptRepository.deleteAll(attempts);
                jobRepository.deleteAllById(jobIds);
                accountRepository.deleteById(accountId);
            });
        }
    }
}
