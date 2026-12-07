
package com.queuepilot.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.queuepilot.dto.request.JobSubmissionRequest;
import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.entity.JobAttempt;
import com.queuepilot.handler.ConcurrencyTestJobHandler;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.JobAttemptRepository;
import com.queuepilot.repository.JobRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;

import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;

import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.util.ReflectionTestUtils;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.containers.PostgreSQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;


import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest
@Testcontainers
@Import(JobMessageConsumerTestcontainersIntegrationTest.ConcurrencyTestConfig.class)
class JobMessageConsumerTestcontainersIntegrationTest {

    private static final String STREAM_KEY = "queuepilot:jobs";
    private static final String CONSUMER_GROUP = "queuepilot-workers";

    @Container
    static final PostgreSQLContainer<?> postgres =
            new PostgreSQLContainer<>("postgres:17-alpine")
                    .withDatabaseName("queuepilot_test")
                    .withUsername("queuepilot")
                    .withPassword("queuepilot_test_password");

    @Container
    static final GenericContainer<?> redis =
            new GenericContainer<>("redis:7-alpine")
                    .withExposedPorts(6379);

    @DynamicPropertySource
    static void configureProperties(DynamicPropertyRegistry registry) {

        registry.add("spring.datasource.url", postgres::getJdbcUrl);
        registry.add("spring.datasource.username", postgres::getUsername);
        registry.add("spring.datasource.password", postgres::getPassword);

        registry.add("spring.data.redis.host", redis::getHost);
        registry.add(
                "spring.data.redis.port",
                () -> redis.getMappedPort(6379)
        );

        // Disable automatic polling. Tests invoke consumers manually.
        registry.add("queuepilot.worker.enabled", () -> false);
        registry.add("queuepilot.worker.poll-interval-ms", () -> 3600000);
        registry.add("queuepilot.worker.pending-idle-ms", () -> 0);
        registry.add("queuepilot.worker.block-timeout-ms", () -> 1);

        registry.add("queuepilot.outbox.enabled", () -> false);
        registry.add("queuepilot.outbox.poll-interval-ms", () -> 3600000);

        registry.add("queuepilot.lease-recovery.enabled", () -> false);
    }

    @Autowired
    private AccountRepository accountRepository;

    @Autowired
    private JobRepository jobRepository;

    @Autowired
    private JobAttemptRepository jobAttemptRepository;

    @Autowired
    private JobSubmissionService jobSubmissionService;

    @Autowired
    private OutboxPublishingScheduler outboxPublishingScheduler;

    @Autowired
    private JobExecutionService jobExecutionService;

    @Autowired
    private ObjectMapper objectMapper;

    @Autowired
    private StringRedisTemplate redisTemplate;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private ConcurrencyTestJobHandler concurrencyTestJobHandler;

    @BeforeEach
    void resetRedisStreamAndConsumerGroup() {

        redisTemplate.delete(STREAM_KEY);

        redisTemplate.opsForStream()
                .createGroup(
                        STREAM_KEY,
                        ReadOffset.from("0-0"),
                        CONSUMER_GROUP
                );
    }

    private Job submitEmailJob(String accountName) {

        Account account = accountRepository.save(
                new Account(accountName)
        );

        JobSubmissionRequest request = new JobSubmissionRequest(
                "EMAIL",
                Map.of(
                        "to", "consumer-test@example.com",
                        "subject", "QueuePilot Consumer Test",
                        "body", "Testing Redis consumer execution"
                ),
                "HIGH",
                3,
                300,
                null
        );

        return jobSubmissionService.submitJob(
                account.getId(),
                request,
                "consumer-integration-" + UUID.randomUUID()
        );
    }

    private Job submitConcurrencyJob(Account account, int sequence) {

        JobSubmissionRequest request = new JobSubmissionRequest(
                "CONCURRENCY_TEST",
                Map.of("sequence", sequence),
                "HIGH",
                3,
                300,
                null
        );

        return jobSubmissionService.submitJob(
                account.getId(),
                request,
                "concurrency-integration-" + UUID.randomUUID()
        );
    }

    private void publishOutboxEvents() {

        ReflectionTestUtils.setField(
                outboxPublishingScheduler,
                "enabled",
                true
        );

        outboxPublishingScheduler.publishPendingEvents();
    }

    private JobMessageConsumer createWorker(String workerId) {
        return createWorker(workerId, 10, 0);
    }

    private JobMessageConsumer createWorker(
            String workerId,
            int batchSize,
            long pendingIdleMs
    ) {
        return new JobMessageConsumer(
                redisTemplate,
                objectMapper,
                jobExecutionService,
                jobRepository,
                STREAM_KEY,
                CONSUMER_GROUP,
                workerId,
                true,
                batchSize,
                1,
                pendingIdleMs
        );
    }

    private JobAttempt findLatestAttempt(UUID jobId) {

        return jobAttemptRepository
                .findFirstByJob_IdOrderByAttemptNumberDesc(jobId)
                .orElseThrow();
    }

    private boolean allJobsSucceeded(List<UUID> jobIds) {

        List<Job> jobs = jobRepository.findAllById(jobIds)
                .stream()
                .toList();

        return jobs.size() == jobIds.size()
                && jobs.stream()
                .allMatch(job -> "SUCCEEDED".equals(job.getStatus()));
    }

    private void runWorkerUntilComplete(
            JobMessageConsumer worker,
            List<UUID> jobIds,
            CountDownLatch startGate
    ) throws InterruptedException {

        startGate.await();

        long deadline = System.nanoTime()
                + TimeUnit.SECONDS.toNanos(45);

        while (System.nanoTime() < deadline) {

            if (allJobsSucceeded(jobIds)) {
                return;
            }

            worker.poll();

            if (!allJobsSucceeded(jobIds)) {
                Thread.sleep(10);
            }
        }
    }

    @Test
    void shouldConsumeExecuteAndAcknowledgeSubmittedJob() {

        Job submittedJob = submitEmailJob(
                "Consumer Integration Test Account"
        );

        UUID jobId = submittedJob.getId();

        assertThat(submittedJob.getStatus()).isEqualTo("QUEUED");

        publishOutboxEvents();

        Long streamLength = redisTemplate.opsForStream()
                .size(STREAM_KEY);

        assertThat(streamLength).isEqualTo(1L);

        // Manually run worker-1 because automatic polling is disabled.
        createWorker("queuepilot-worker-1").poll();

        Job completedJob = jobRepository.findById(jobId)
                .orElseThrow();

        assertThat(completedJob.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(completedJob.getAttemptCount()).isEqualTo(1);

        assertThat(completedJob.getResult())
                .containsEntry("status", "ACCEPTED")
                .containsEntry("jobType", "EMAIL")
                .containsEntry("recipient", "consumer-test@example.com");

        JobAttempt attempt = findLatestAttempt(jobId);

        assertThat(attempt.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(attempt.getWorkerId()).isEqualTo("queuepilot-worker-1");

        var pendingSummary = redisTemplate.opsForStream()
                .pending(STREAM_KEY, CONSUMER_GROUP);

        assertThat(pendingSummary.getTotalPendingMessages()).isZero();

        Boolean published = jdbcTemplate.queryForObject(
                """
                SELECT published_at IS NOT NULL
                FROM outbox_events
                WHERE job_id = ?
                """,
                Boolean.class,
                jobId
        );

        assertThat(published).isTrue();
    }

    @Test
    void shouldRecoverPendingMessageFromDeadConsumer() {

        // 1. Submit a job and publish its outbox event.
        Job submittedJob = submitEmailJob(
                "Dead Consumer Recovery Test Account"
        );

        UUID jobId = submittedJob.getId();

        assertThat(submittedJob.getStatus()).isEqualTo("QUEUED");

        publishOutboxEvents();

        // 2. Simulate worker-1 reading the message.
        // It deliberately does not acknowledge the message.
        var records = redisTemplate.opsForStream().read(
                Consumer.from(CONSUMER_GROUP, "worker-1"),
                StreamReadOptions.empty().count(1),
                StreamOffset.create(
                        STREAM_KEY,
                        ReadOffset.lastConsumed()
                )
        );

        assertThat(records).isNotNull().hasSize(1);

        // 3. Verify the message is pending under worker-1.
        var pendingBeforeRecovery = redisTemplate.opsForStream()
                .pending(STREAM_KEY, CONSUMER_GROUP);

        assertThat(pendingBeforeRecovery.getTotalPendingMessages())
                .isEqualTo(1L);

        // Simulated worker-1 crashes. Its message remains pending.

        // 4. Worker-2 claims and processes the pending message.
        JobMessageConsumer worker2 = createWorker("worker-2");

        worker2.poll();

        // 5. Verify successful execution.
        Job completedJob = jobRepository.findById(jobId)
                .orElseThrow();

        assertThat(completedJob.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(completedJob.getAttemptCount()).isEqualTo(1);

        assertThat(completedJob.getResult())
                .containsEntry("status", "ACCEPTED")
                .containsEntry("jobType", "EMAIL")
                .containsEntry("recipient", "consumer-test@example.com");

        JobAttempt attempt = findLatestAttempt(jobId);

        assertThat(attempt.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(attempt.getWorkerId()).isEqualTo("worker-2");

        // 6. Verify worker-2 acknowledged the recovered message.
        var pendingAfterRecovery = redisTemplate.opsForStream()
                .pending(STREAM_KEY, CONSUMER_GROUP);

        assertThat(pendingAfterRecovery.getTotalPendingMessages())
                .isZero();
    }

    @Test
    void shouldProcessJobsConcurrentlyAcrossMultipleWorkers()
            throws Exception {

        int totalJobs = 12;
        int workerCount = 3;

        Account account = accountRepository.save(
                new Account("Concurrent Worker Integration Test Account")
        );

        List<UUID> jobIds = new ArrayList<>();

        // Submit 12 independent jobs.
        for (int i = 0; i < totalJobs; i++) {
            Job job = submitConcurrencyJob(account, i);

            assertThat(job.getStatus()).isEqualTo("QUEUED");

            jobIds.add(job.getId());
        }

        publishOutboxEvents();

        assertThat(redisTemplate.opsForStream().size(STREAM_KEY))
                .isEqualTo((long) totalJobs);

        // Use a nonzero pending idle threshold so active workers
        // do not claim each other's newly-read messages.
        List<JobMessageConsumer> workers = List.of(
                createWorker("concurrent-worker-1", 1, 60_000),
                createWorker("concurrent-worker-2", 1, 60_000),
                createWorker("concurrent-worker-3", 1, 60_000)
        );

        ExecutorService executor = Executors.newFixedThreadPool(workerCount);
        CountDownLatch startGate = new CountDownLatch(1);

        try {
            List<Future<?>> workerTasks = new ArrayList<>();

            for (JobMessageConsumer worker : workers) {
                workerTasks.add(
                    executor.submit(() -> {
                        try {
                            runWorkerUntilComplete(
                                    worker,
                                    jobIds,
                                    startGate
                            );
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                            throw new IllegalStateException(
                                    "Worker thread was interrupted",
                                    e
                            );
                        }
                    })
                );
            }

            // Start all three worker loops together.
            startGate.countDown();

            // The test handler blocks until three executions overlap.
            assertThat(
                    concurrencyTestJobHandler.awaitFirstThreeExecutions(
                            20,
                            TimeUnit.SECONDS
                    )
            ).as("Three worker executions should overlap")
                    .isTrue();

            // Wait for all worker loops to finish.
            for (Future<?> task : workerTasks) {
                task.get(50, TimeUnit.SECONDS);
            }

        } finally {
            executor.shutdownNow();
            assertThat(executor.awaitTermination(10, TimeUnit.SECONDS))
                    .isTrue();
        }

        // Every submitted job must have completed successfully.
        assertThat(allJobsSucceeded(jobIds)).isTrue();

        List<Job> completedJobs = jobRepository.findAllById(jobIds)
                .stream()
                .toList();

        assertThat(completedJobs).hasSize(totalJobs);

        assertThat(completedJobs)
                .allSatisfy(job -> {
                    assertThat(job.getStatus()).isEqualTo("SUCCEEDED");
                    assertThat(job.getAttemptCount()).isEqualTo(1);
                });

        // Each job must have exactly one successful attempt.
        List<JobAttempt> attempts = jobAttemptRepository.findAll()
                .stream()
                .filter(attempt -> jobIds.contains(
                        attempt.getJob().getId()
                ))
                .toList();

        assertThat(attempts).hasSize(totalJobs);

        assertThat(attempts)
                .allSatisfy(attempt -> {
                    assertThat(attempt.getStatus()).isEqualTo("SUCCEEDED");
                    assertThat(attempt.getWorkerId()).startsWith(
                            "concurrent-worker-"
                    );
                });

        // Verify that all three workers actually processed jobs.
        assertThat(
                attempts.stream()
                        .map(JobAttempt::getWorkerId)
                        .distinct()
                        .toList()
        ).hasSize(workerCount);

        // The handler must have observed at least three simultaneous executions.
        assertThat(
                concurrencyTestJobHandler.getMaxConcurrentExecutions()
        ).isGreaterThanOrEqualTo(workerCount);

        // All Redis messages must have been acknowledged.
        var pendingSummary = redisTemplate.opsForStream()
                .pending(STREAM_KEY, CONSUMER_GROUP);

        assertThat(pendingSummary.getTotalPendingMessages()).isZero();
    }

    @TestConfiguration
    static class ConcurrencyTestConfig {

        @Bean
        ConcurrencyTestJobHandler concurrencyTestJobHandler() {
            return new ConcurrencyTestJobHandler();
        }
    }
}
