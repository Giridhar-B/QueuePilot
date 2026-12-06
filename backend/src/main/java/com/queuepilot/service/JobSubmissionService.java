
package com.queuepilot.service;

import com.queuepilot.dto.request.JobSubmissionRequest;
import com.queuepilot.entity.Account;
import com.queuepilot.entity.Job;
import com.queuepilot.entity.OutboxEvent;
import com.queuepilot.repository.AccountRepository;
import com.queuepilot.repository.JobRepository;
import com.queuepilot.repository.OutboxEventRepository;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
public class JobSubmissionService {

    private final JobRepository jobRepository;
    private final AccountRepository accountRepository;
    private final OutboxEventRepository outboxEventRepository;

    public JobSubmissionService(
            JobRepository jobRepository,
            AccountRepository accountRepository,
            OutboxEventRepository outboxEventRepository
    ) {
        this.jobRepository = jobRepository;
        this.accountRepository = accountRepository;
        this.outboxEventRepository = outboxEventRepository;
    }

    @Transactional
    public Job submitJob(
            UUID accountId,
            JobSubmissionRequest request,
            String idempotencyKey
    ) {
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

        if (idempotencyKey != null && !idempotencyKey.isBlank()) {
            Job existingJob = jobRepository
                    .findByAccount_IdAndIdempotencyKey(
                            accountId,
                            idempotencyKey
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
                        && (request.availableAt() == null
                            || Objects.equals(
                                    existingJob.getAvailableAt(),
                                    request.availableAt()
                            ));

                if (!equivalent) {
                    throw new ResponseStatusException(
                            HttpStatus.CONFLICT,
                            "Idempotency key was already used with a different request"
                    );
                }

                return existingJob;
            }
        }

        Job job = new Job(
                account,
                request.type(),
                "QUEUED",
                request.payload(),
                priority,
                idempotencyKey,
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

        return job;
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
            default -> throw new ResponseStatusException(
                    HttpStatus.BAD_REQUEST,
                    "Priority must be LOW, NORMAL, HIGH or CRITICAL"
            );
        };
    }
}
