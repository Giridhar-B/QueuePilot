
package com.queuepilot.service;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import com.queuepilot.dto.request.JobSubmissionRequest;
import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.entity.OutboxEvent;
import com.queuepilot.metrics.JobMetrics;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.JobRepository;
import com.queuepilot.repository.OutboxEventRepository;

import org.springframework.http.HttpStatus;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.PreparedStatementCallback;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class JobSubmissionService {

    private static final int MAX_PAYLOAD_BYTES = 64 * 1024;
    private static final int MAX_PAYLOAD_ENTRIES = 100;
    private static final int MAX_IDEMPOTENCY_KEY_LENGTH = 255;

    private final JobRepository jobRepository;
    private final AccountRepository accountRepository;
    private final OutboxEventRepository outboxEventRepository;
    private final JdbcTemplate jdbcTemplate;
    private final ObjectMapper objectMapper;
    private final JobMetrics jobMetrics;

    public JobSubmissionService(
            JobRepository jobRepository,
            AccountRepository accountRepository,
            OutboxEventRepository outboxEventRepository,
            JdbcTemplate jdbcTemplate,
            ObjectMapper objectMapper,
            JobMetrics jobMetrics
    ) {
        this.jobRepository = jobRepository;
        this.accountRepository = accountRepository;
        this.outboxEventRepository = outboxEventRepository;
        this.jdbcTemplate = jdbcTemplate;
        this.objectMapper = objectMapper;
        this.jobMetrics = jobMetrics;
    }

    @Transactional
    public Job submitJob(
            UUID accountId,
            JobSubmissionRequest request,
            String idempotencyKey
    ) {
        if (request == null) {
            throw badRequest("Job request is required");
        }

        validatePayload(request.payload());

        String normalizedKey = normalizeIdempotencyKey(idempotencyKey);

        Account account = accountRepository.findById(accountId)
                .orElseThrow(() -> new ResponseStatusException(
                        HttpStatus.NOT_FOUND,
                        "Account not found"
                ));

        int priority = resolvePriority(request.priority());

        int maxAttempts = request.maxAttempts() != null
                ? request.maxAttempts() : 3;

        int timeoutSeconds = request.timeoutSeconds() != null
                ? request.timeoutSeconds() : 300;

        if (normalizedKey != null) {
            acquireIdempotencyLock(accountId, normalizedKey);

            Job existingJob = jobRepository
                    .findByAccount_IdAndIdempotencyKey(
                            accountId,
                            normalizedKey
                    )
                    .orElse(null);

            if (existingJob != null) {
                boolean equivalent =
                        existingJob.getJobType().equals(request.type())
                        && Objects.equals(
                                existingJob.getPayload(),
                                request.payload()
                        )
                        && existingJob.getPriority() == priority
                        && existingJob.getMaxAttempts() == maxAttempts
                        && existingJob.getTimeoutSeconds() == timeoutSeconds
                        && availabilityMatches(
                                existingJob,
                                request.availableAt()
                        );

                if (!equivalent) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Idempotency key was already used with a different request"
                    );
                }

                // Idempotent replay: do not count as a new submission.
                return existingJob;
            }
        }

        Job job = new Job(
                account,
                request.type(),
                "QUEUED",
                request.payload(),
                priority,
                normalizedKey,
                maxAttempts,
                timeoutSeconds,
                request.availableAt()
        );

        job = jobRepository.save(job);

        OutboxEvent event = new OutboxEvent(
                job,
                "JOB_SUBMITTED",
                Map.of(
                        "jobId", job.getId().toString(),
                        "jobType", job.getJobType()
                ),
                job.getAvailableAt()
        );

        outboxEventRepository.save(event);

        // Count only if the transaction successfully commits.
        recordSubmissionAfterCommit();

        return job;
    }

    private void recordSubmissionAfterCommit() {
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(
                    new TransactionSynchronization() {
                        @Override
                        public void afterCommit() {
                            jobMetrics.recordSubmission();
                        }
                    }
            );
        } else {
            jobMetrics.recordSubmission();
        }
    }

    private void validatePayload(Map<String, Object> payload) {
        if (payload == null || payload.isEmpty()) {
            throw badRequest("Payload must not be empty");
        }

        if (payload.size() > MAX_PAYLOAD_ENTRIES) {
            throw badRequest(
                    "Payload must not contain more than "
                            + MAX_PAYLOAD_ENTRIES + " top-level entries"
            );
        }

        try {
            int payloadSize = objectMapper.writeValueAsBytes(payload).length;

            if (payloadSize > MAX_PAYLOAD_BYTES) {
                throw badRequest(
                        "Serialized payload must not exceed 65536 bytes"
                );
            }
        } catch (JsonProcessingException exception) {
            throw badRequest("Payload contains unsupported JSON values");
        }
    }

    private String normalizeIdempotencyKey(String idempotencyKey) {
        if (idempotencyKey == null || idempotencyKey.isBlank()) {
            return null;
        }

        String normalizedKey = idempotencyKey.trim();

        if (normalizedKey.length() > MAX_IDEMPOTENCY_KEY_LENGTH) {
            throw badRequest(
                    "Idempotency-Key must not exceed 255 characters"
            );
        }

        return normalizedKey;
    }

    private void acquireIdempotencyLock(
            UUID accountId,
            String idempotencyKey
    ) {
        String lockKey = accountId + ":" + idempotencyKey;

        jdbcTemplate.execute(
                "SELECT pg_advisory_xact_lock(hashtextextended(?, 0))",
                (PreparedStatementCallback<Void>) statement -> {
                    statement.setString(1, lockKey);
                    statement.execute();
                    return null;
                }
        );
    }

    private boolean availabilityMatches(
            Job existingJob,
            Instant requestedAvailableAt
    ) {
        Instant existingAvailableAt = existingJob.getAvailableAt();

        if (requestedAvailableAt != null) {
            return Objects.equals(
                    existingAvailableAt,
                    requestedAvailableAt
            );
        }

        // A request without availableAt means immediate execution,
        // so it must not match a job scheduled for the future.
        return existingAvailableAt != null
                && !existingAvailableAt.isAfter(Instant.now());
    }

    private int resolvePriority(String priority) {
        if (priority == null || priority.isBlank()) {
            return 2;
        }

        return switch (priority.trim().toUpperCase()) {
            case "LOW" -> 1;
            case "NORMAL" -> 2;
            case "HIGH" -> 3;
            case "CRITICAL" -> 4;
            default -> throw badRequest(
                    "Priority must be LOW, NORMAL, HIGH or CRITICAL"
            );
        };
    }

    private ResponseStatusException badRequest(String message) {
        return new ResponseStatusException(
                HttpStatus.BAD_REQUEST,
                message
        );
    }
}
