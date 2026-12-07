
package com.queuepilot.service;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.queuepilot.entity.Job;
import com.queuepilot.repository.JobRepository;

import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.SmartLifecycle;
import org.springframework.data.redis.connection.stream.Consumer;
import org.springframework.data.redis.connection.stream.MapRecord;
import org.springframework.data.redis.connection.stream.ReadOffset;
import org.springframework.data.redis.connection.stream.StreamOffset;
import org.springframework.data.redis.connection.stream.StreamReadOptions;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

@Component
public class JobMessageConsumer implements SmartLifecycle {

    private static final Logger log =
            LoggerFactory.getLogger(JobMessageConsumer.class);

    private final StringRedisTemplate redisTemplate;
    private final ObjectMapper objectMapper;
    private final JobExecutionService jobExecutionService;
    private final JobRepository jobRepository;

    private final String streamKey;
    private final String consumerGroup;
    private final String workerId;
    private final boolean workerEnabled;
    private final int batchSize;
    private final long blockTimeoutMs;
    private final long pendingIdleMs;

    @Value("${queuepilot.worker.shutdown-timeout:PT10M}")
    private Duration shutdownTimeout = Duration.ofMinutes(10);

    private final AtomicBoolean shutdownRequested = new AtomicBoolean(false);
    private final AtomicBoolean pollInProgress = new AtomicBoolean(false);

    private final Object pollMonitor = new Object();

    private volatile boolean running;

    public JobMessageConsumer(
            StringRedisTemplate redisTemplate,
            ObjectMapper objectMapper,
            JobExecutionService jobExecutionService,
            JobRepository jobRepository,
            @Value("${queuepilot.redis.stream-key:queuepilot:jobs}")
            String streamKey,
            @Value("${queuepilot.worker.consumer-group:queuepilot-workers}")
            String consumerGroup,
            @Value("${queuepilot.worker.id:queuepilot-worker-1}")
            String workerId,
            @Value("${queuepilot.worker.enabled:true}")
            boolean workerEnabled,
            @Value("${queuepilot.worker.batch-size:10}")
            int batchSize,
            @Value("${queuepilot.worker.block-timeout-ms:2000}")
            long blockTimeoutMs,
            @Value("${queuepilot.worker.pending-idle-ms:30000}")
            long pendingIdleMs
    ) {
        this.redisTemplate = redisTemplate;
        this.objectMapper = objectMapper;
        this.jobExecutionService = jobExecutionService;
        this.jobRepository = jobRepository;
        this.streamKey = streamKey;
        this.consumerGroup = consumerGroup;
        this.workerId = workerId;
        this.workerEnabled = workerEnabled;
        this.batchSize = batchSize;
        this.blockTimeoutMs = blockTimeoutMs;
        this.pendingIdleMs = pendingIdleMs;
    }

    @Override
    public void start() {
        if (!workerEnabled) {
            return;
        }

        shutdownRequested.set(false);
        running = true;

        log.info("Redis worker {} started", workerId);
    }

    @Override
    public void stop() {
        stop(null);
    }

    @Override
    public void stop(Runnable callback) {
        shutdownRequested.set(true);
        running = false;

        log.info(
                "Redis worker {} shutting down; waiting for active polling to finish",
                workerId
        );

        try {
            awaitActivePoll();
        } finally {
            log.info("Redis worker {} stopped", workerId);

            if (callback != null) {
                callback.run();
            }
        }
    }

    private void awaitActivePoll() {
        if (!pollInProgress.get()) {
            return;
        }

        long timeoutNanos = shutdownTimeout.toNanos();
        long deadline = System.nanoTime() + timeoutNanos;

        synchronized (pollMonitor) {
            while (pollInProgress.get()) {
                long remainingNanos = deadline - System.nanoTime();

                if (remainingNanos <= 0) {
                    log.warn(
                            "Worker {} shutdown drain timed out after {}. "
                                    + "The active poll was not interrupted.",
                            workerId,
                            shutdownTimeout
                    );
                    return;
                }

                try {
                    TimeUnit.NANOSECONDS.timedWait(
                            pollMonitor,
                            remainingNanos
                    );
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();

                    log.warn(
                            "Interrupted while waiting for worker {} to drain",
                            workerId
                    );
                    return;
                }
            }
        }
    }

    @Override
    public boolean isRunning() {
        return running;
    }

    @Override
    public boolean isAutoStartup() {
        return workerEnabled;
    }

    @Override
    public int getPhase() {
        // Stop this lifecycle component before lower-phase components.
        return Integer.MAX_VALUE;
    }

    @Scheduled(
            fixedDelayString = "${queuepilot.worker.poll-interval-ms:1000}"
    )
    public void poll() {
        if (!workerEnabled || shutdownRequested.get()) {
            return;
        }

        // Prevent overlapping poll executions.
        if (!pollInProgress.compareAndSet(false, true)) {
            return;
        }

        try {
            // Shutdown may have started between the initial check and CAS.
            if (shutdownRequested.get()) {
                return;
            }

            recoverPendingMessages();

            if (shutdownRequested.get()) {
                return;
            }

            consumeNewMessages();

        } catch (Exception exception) {
            log.error("Redis worker polling failed", exception);
        } finally {
            pollInProgress.set(false);

            synchronized (pollMonitor) {
                pollMonitor.notifyAll();
            }
        }
    }

    private void consumeNewMessages() {
        List<MapRecord<String, Object, Object>> records =
                redisTemplate.opsForStream().read(
                        Consumer.from(consumerGroup, workerId),
                        StreamReadOptions.empty()
                                .count(batchSize)
                                .block(Duration.ofMillis(blockTimeoutMs)),
                        StreamOffset.create(
                                streamKey,
                                ReadOffset.lastConsumed()
                        )
                );

        if (records == null || records.isEmpty()) {
            return;
        }

        for (MapRecord<String, Object, Object> record : records) {
            // Leave the remaining fetched messages pending during shutdown.
            if (shutdownRequested.get()) {
                break;
            }

            processRecord(record);
        }
    }

    private void recoverPendingMessages() {
        var pending = redisTemplate.opsForStream().pending(
                streamKey,
                consumerGroup,
                org.springframework.data.domain.Range.unbounded(),
                batchSize,
                Duration.ofMillis(pendingIdleMs)
        );

        if (pending == null || pending.isEmpty()) {
            return;
        }

        for (var message : pending) {
            if (shutdownRequested.get()) {
                return;
            }

            var claimedRecords = redisTemplate.opsForStream().claim(
                    streamKey,
                    consumerGroup,
                    workerId,
                    Duration.ofMillis(pendingIdleMs),
                    message.getId()
            );

            if (claimedRecords == null || claimedRecords.isEmpty()) {
                continue;
            }

            for (MapRecord<String, Object, Object> record : claimedRecords) {
                if (shutdownRequested.get()) {
                    return;
                }

                processRecord(record);
            }
        }
    }

    void processRecord(
            MapRecord<String, Object, Object> record
    ) {
        String recordId = record.getId().getValue();

        try {
            Map<Object, Object> fields = record.getValue();

            String eventType = asString(fields.get("eventType"));
            String payloadJson = asString(fields.get("payload"));

            if (eventType == null || payloadJson == null) {
                log.error(
                        "Invalid Redis message {}: missing eventType or payload",
                        recordId
                );
                return;
            }

            if (!"JOB_SUBMITTED".equals(eventType)
                    && !"JOB_RETRY_SCHEDULED".equals(eventType)) {
                log.warn(
                        "Unsupported Redis event type {} in message {}",
                        eventType,
                        recordId
                );
                return;
            }

            Map<String, Object> payload = objectMapper.readValue(
                    payloadJson,
                    new TypeReference<Map<String, Object>>() {}
            );

            Object rawJobId = payload.get("jobId");

            if (rawJobId == null) {
                log.error(
                        "Redis message {} has no jobId",
                        recordId
                );
                return;
            }

            UUID jobId = UUID.fromString(rawJobId.toString());

            JobExecutionOutcome outcome =
                    jobExecutionService.executeJob(jobId, workerId);

            if (outcome == JobExecutionOutcome.NOT_CLAIMED
                    && !isSafeToAcknowledge(jobId)) {

                log.debug(
                        "Job {} was not claimed; keeping Redis message {} pending",
                        jobId,
                        recordId
                );
                return;
            }

            acknowledge(record);

        } catch (Exception exception) {
            log.error(
                    "Failed to process Redis message {}. It will remain pending.",
                    recordId,
                    exception
            );
        }
    }

    private boolean isSafeToAcknowledge(UUID jobId) {
        return jobRepository.findById(jobId)
                .map(job -> {
                    String status = job.getStatus();

                    if ("SUCCEEDED".equals(status)
                            || "FAILED".equals(status)
                            || "DEAD".equals(status)
                            || "CANCELLED".equals(status)) {
                        return true;
                    }

                    if ("RUNNING".equals(status)) {
                        Instant leaseExpiresAt = job.getLeaseExpiresAt();

                        return leaseExpiresAt != null
                                && leaseExpiresAt.isAfter(Instant.now());
                    }

                    if ("RETRY_WAIT".equals(status)) {
                        return true;
                    }

                    return false;
                })
                .orElse(true);
    }

    private String asString(Object value) {
        return value == null ? null : value.toString();
    }

    private void acknowledge(
            MapRecord<String, Object, Object> record
    ) {
        Long acknowledged = redisTemplate.opsForStream().acknowledge(
                streamKey,
                consumerGroup,
                record.getId()
        );

        if (acknowledged == null || acknowledged == 0) {
            log.warn(
                    "Redis message {} was not acknowledged",
                    record.getId().getValue()
            );
        }
    }
}
