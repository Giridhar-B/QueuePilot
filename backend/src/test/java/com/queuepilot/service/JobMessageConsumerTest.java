
package com.queuepilot.service;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.queuepilot.entity.Job;
import com.queuepilot.repository.JobRepository;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.RecordId;
import org.springframework.data.redis.connection.stream.StreamRecords;
import org.springframework.data.redis.core.StreamOperations;
import org.springframework.data.redis.core.StringRedisTemplate;

import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;
import static org.mockito.Mockito.lenient;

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
                createRecord("JOB_SUBMITTED", jobId);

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
                createRecord("JOB_SUBMITTED", jobId);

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
                createRecord("JOB_RETRY_SCHEDULED", jobId);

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
                createRecord("JOB_SUBMITTED", jobId);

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
                createRecord("JOB_SUBMITTED", jobId);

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
                createRecord("JOB_SUBMITTED", jobId);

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
                createRecord("UNKNOWN_EVENT", jobId);

        consumer.processRecord(record);

        verify(jobExecutionService, never())
                .executeJob(any(), any());

        verify(streamOperations, never()).acknowledge(
                eq(STREAM_KEY),
                eq(CONSUMER_GROUP),
                any(RecordId.class)
        );
    }

    private MapRecord<String, Object, Object> createRecord(
            String eventType,
            UUID id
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
                .withId(RecordId.of("1-0"));
    }
}
