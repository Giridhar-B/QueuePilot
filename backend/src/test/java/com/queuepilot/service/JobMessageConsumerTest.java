
package com.queuepilot.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.queuepilot.entity.Job;
import com.queuepilot.repository.JobRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.util.ReflectionTestUtils;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.lenient;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobMessageConsumerTest {

    private static final String STREAM_KEY = "queuepilot:jobs";
    private static final String CONSUMER_GROUP = "queuepilot-workers";
    private static final String WORKER_ID = "worker-1";

    @Mock
    private StringRedisTemplate redisTemplate;

    @Mock
    private StreamOperations<String, Object, Object> streamOperations;

    @Mock
    private JobExecutionService jobExecutionService;

    @Mock
    private JobRepository jobRepository;

    @Mock
    private Job job;

    private JobMessageConsumer consumer;
    private ObjectMapper objectMapper;
    private UUID jobId;

    @BeforeEach
    void setUp() {
        objectMapper = new ObjectMapper();
        jobId = UUID.randomUUID();

        lenient().when(redisTemplate.opsForStream())
                .thenReturn(streamOperations);

        consumer = new JobMessageConsumer(
                redisTemplate,
                objectMapper,
                jobExecutionService,
                jobRepository,
                STREAM_KEY,
                CONSUMER_GROUP,
                WORKER_ID,
                true,
                10,
                2000,
                30000
        );
    }

    @Test
    void shouldExecuteAndAcknowledgeSuccessfullyProcessedJob()
            throws Exception {

        when(jobExecutionService.executeJob(jobId, WORKER_ID))
                .thenReturn(JobExecutionOutcome.SUCCEEDED);

        MapRecord<String, Object, Object> record =
                createRecord("JOB_SUBMITTED", jobId, "1-0");

        consumer.processRecord(record);

        verify(jobExecutionService)
                .executeJob(jobId, WORKER_ID);

        verify(streamOperations).acknowledge(
                STREAM_KEY,
                CONSUMER_GROUP,
                record.getId()
        );
    }

    @Test
    void shouldAcknowledgeJobAfterExecutionFailureIsPersisted()
            throws Exception {

        when(jobExecutionService.executeJob(jobId, WORKER_ID))
                .thenReturn(JobExecutionOutcome.FAILED);

        MapRecord<String, Object, Object> record =
                createRecord("JOB_SUBMITTED", jobId, "1-0");

        consumer.processRecord(record);

        verify(streamOperations).acknowledge(
                STREAM_KEY,
                CONSUMER_GROUP,
                record.getId()
        );
    }

    @Test
    void shouldAcknowledgeRetryScheduledJob()
            throws Exception {

        when(jobExecutionService.executeJob(jobId, WORKER_ID))
                .thenReturn(JobExecutionOutcome.NOT_CLAIMED);

        when(jobRepository.findById(jobId))
                .thenReturn(Optional.of(job));

        when(job.getStatus()).thenReturn("RETRY_WAIT");

        MapRecord<String, Object, Object> record =
                createRecord("JOB_RETRY_SCHEDULED", jobId, "1-0");

        consumer.processRecord(record);

        verify(streamOperations).acknowledge(
                STREAM_KEY,
                CONSUMER_GROUP,
                record.getId()
        );
    }

    @Test
    void shouldAcknowledgeJobAlreadyRunningWithValidLease()
            throws Exception {

        when(jobExecutionService.executeJob(jobId, WORKER_ID))
                .thenReturn(JobExecutionOutcome.NOT_CLAIMED);

        when(jobRepository.findById(jobId))
                .thenReturn(Optional.of(job));

        when(job.getStatus()).thenReturn("RUNNING");

        when(job.getLeaseExpiresAt())
                .thenReturn(Instant.now().plusSeconds(60));

        MapRecord<String, Object, Object> record =
                createRecord("JOB_SUBMITTED", jobId, "1-0");

        consumer.processRecord(record);

        verify(streamOperations).acknowledge(
                STREAM_KEY,
                CONSUMER_GROUP,
                record.getId()
        );
    }

    @Test
    void shouldKeepQueuedJobMessagePendingWhenNotClaimed()
            throws Exception {

        when(jobExecutionService.executeJob(jobId, WORKER_ID))
                .thenReturn(JobExecutionOutcome.NOT_CLAIMED);

        when(jobRepository.findById(jobId))
                .thenReturn(Optional.of(job));

        when(job.getStatus()).thenReturn("QUEUED");

        MapRecord<String, Object, Object> record =
                createRecord("JOB_SUBMITTED", jobId, "1-0");

        consumer.processRecord(record);

        verify(streamOperations, never()).acknowledge(
                eq(STREAM_KEY),
                eq(CONSUMER_GROUP),
                any(RecordId.class)
        );
    }

    @Test
    void shouldKeepMessagePendingWhenExecutionThrowsException()
            throws Exception {

        when(jobExecutionService.executeJob(jobId, WORKER_ID))
                .thenThrow(new RuntimeException("Database unavailable"));

        MapRecord<String, Object, Object> record =
                createRecord("JOB_SUBMITTED", jobId, "1-0");

        assertDoesNotThrow(() -> consumer.processRecord(record));

        verify(streamOperations, never()).acknowledge(
                eq(STREAM_KEY),
                eq(CONSUMER_GROUP),
                any(RecordId.class)
        );
    }

    @Test
    void shouldNotAcknowledgeUnsupportedEventType()
            throws Exception {

        MapRecord<String, Object, Object> record =
                createRecord("UNKNOWN_EVENT", jobId, "1-0");

        consumer.processRecord(record);

        verify(jobExecutionService, never())
                .executeJob(any(), any());

        verify(streamOperations, never()).acknowledge(
                eq(STREAM_KEY),
                eq(CONSUMER_GROUP),
                any(RecordId.class)
        );
    }

    @Test
    void shouldNotPollAfterShutdown() {
        consumer.stop();

        consumer.poll();

        verifyNoInteractions(streamOperations);
        verifyNoInteractions(jobExecutionService);
    }

    @Test
    void shouldFinishActiveJobAndLeaveRemainingBatchMessagesUnprocessed()
            throws Exception {

        UUID secondJobId = UUID.randomUUID();

        MapRecord<String, Object, Object> firstRecord =
                createRecord("JOB_SUBMITTED", jobId, "1-0");

        MapRecord<String, Object, Object> secondRecord =
                createRecord("JOB_SUBMITTED", secondJobId, "2-0");

        doReturn(List.of(firstRecord, secondRecord))
                .when(streamOperations)
                .read(
                        any(Consumer.class),
                        any(StreamReadOptions.class),
                        any(StreamOffset.class)
                );

        CountDownLatch jobStarted = new CountDownLatch(1);
        CountDownLatch finishJob = new CountDownLatch(1);
        CountDownLatch stopInvoked = new CountDownLatch(1);

        when(jobExecutionService.executeJob(jobId, WORKER_ID))
                .thenAnswer(invocation -> {
                    jobStarted.countDown();

                    if (!finishJob.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException(
                                "Test timed out waiting to finish active job"
                        );
                    }

                    return JobExecutionOutcome.SUCCEEDED;
                });

        ReflectionTestUtils.setField(
                consumer,
                "shutdownTimeout",
                Duration.ofSeconds(5)
        );

        Thread pollThread = new Thread(
                consumer::poll,
                "test-worker-poll"
        );

        Thread shutdownThread = new Thread(() -> {
            stopInvoked.countDown();
            consumer.stop();
        }, "test-worker-shutdown");

        pollThread.start();

        assertTrue(
                jobStarted.await(5, TimeUnit.SECONDS),
                "The first job should start"
        );

        shutdownThread.start();

        assertTrue(
                stopInvoked.await(5, TimeUnit.SECONDS),
                "Shutdown should be initiated"
        );

        // Give the shutdown thread time to set the shutdown flag
        // and begin waiting for the active poll.
        long deadline = System.nanoTime()
                + TimeUnit.SECONDS.toNanos(2);

        while (shutdownThread.getState() != Thread.State.TIMED_WAITING
                && System.nanoTime() < deadline) {
            Thread.yield();
        }

        assertTrue(
                shutdownThread.isAlive(),
                "Shutdown should wait while the active job is executing"
        );

        finishJob.countDown();

        pollThread.join(5000);
        shutdownThread.join(5000);

        assertTrue(!pollThread.isAlive(), "Polling should finish");
        assertTrue(!shutdownThread.isAlive(), "Shutdown should finish");

        verify(jobExecutionService)
                .executeJob(jobId, WORKER_ID);

        verify(jobExecutionService, never())
                .executeJob(secondJobId, WORKER_ID);

        verify(streamOperations).acknowledge(
                STREAM_KEY,
                CONSUMER_GROUP,
                firstRecord.getId()
        );

        verify(streamOperations, never()).acknowledge(
                STREAM_KEY,
                CONSUMER_GROUP,
                secondRecord.getId()
        );
    }

    private MapRecord<String, Object, Object> createRecord(
            String eventType,
            UUID id,
            String recordId
    ) throws Exception {

        String payload = objectMapper.writeValueAsString(
                Map.of("jobId", id.toString())
        );

        return StreamRecords.newRecord()
                .in(STREAM_KEY)
                .ofMap(Map.<Object, Object>of(
                        "eventType", eventType,
                        "payload", payload
                ))
                .withId(RecordId.of(recordId));
    }
}
