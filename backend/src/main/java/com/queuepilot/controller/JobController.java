
package com.queuepilot.controller;

import com.queuepilot.dto.request.JobSubmissionRequest;
import com.queuepilot.dto.response.JobResponse;
import com.queuepilot.dto.response.JobSubmissionResponse;
import com.queuepilot.entity.Job;
import com.queuepilot.repository.JobRepository;
import com.queuepilot.service.JobSubmissionService;

import jakarta.validation.Valid;

import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.bind.annotation.*;

import java.util.UUID;

@RestController
@RequestMapping("/api/v1/jobs")
public class JobController {

    private final JobSubmissionService jobSubmissionService;
    private final JobRepository jobRepository;

    public JobController(
            JobSubmissionService jobSubmissionService,
            JobRepository jobRepository
    ) {
        this.jobSubmissionService = jobSubmissionService;
        this.jobRepository = jobRepository;
    }

    @PostMapping
    public ResponseEntity<JobSubmissionResponse> submitJob(
            @Valid @RequestBody JobSubmissionRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false)
            String idempotencyKey
    ) {
        UUID accountId = getAuthenticatedAccountId();

        Job job = jobSubmissionService.submitJob(
                accountId,
                request,
                idempotencyKey
        );

        JobSubmissionResponse response = new JobSubmissionResponse(
                job.getId(),
                job.getJobType(),
                job.getStatus(),
                resolvePriority(job.getPriority()),
                job.getAttemptCount(),
                job.getMaxAttempts(),
                job.getCreatedAt()
        );

        return ResponseEntity
                .status(HttpStatus.ACCEPTED)
                .body(response);
    }

    @GetMapping("/{jobId}")
    public ResponseEntity<JobResponse> getJob(
            @PathVariable UUID jobId
    ) {
        UUID accountId = getAuthenticatedAccountId();

        return jobRepository
                .findByAccount_IdAndId(accountId, jobId)
                .map(job -> ResponseEntity.ok(new JobResponse(job)))
                .orElseGet(() -> ResponseEntity.notFound().build());
    }

    @GetMapping
    public ResponseEntity<Page<JobResponse>> getJobs(
            @RequestParam(defaultValue = "0") int page,
            @RequestParam(defaultValue = "20") int size,
            @RequestParam(required = false) String status
    ) {
        UUID accountId = getAuthenticatedAccountId();

        if (page < 0 || size < 1 || size > 100) {
            return ResponseEntity.badRequest().build();
        }

        Pageable pageable = PageRequest.of(
                page,
                size,
                Sort.by(Sort.Direction.DESC, "createdAt")
        );

        Page<Job> jobs;

        if (status == null || status.isBlank()) {
            jobs = jobRepository.findByAccount_Id(
                    accountId,
                    pageable
            );
        } else {
            String normalizedStatus = status.trim().toUpperCase();

            if (!isValidStatus(normalizedStatus)) {
                return ResponseEntity.badRequest().build();
            }

            jobs = jobRepository.findByAccount_IdAndStatus(
                    accountId,
                    normalizedStatus,
                    pageable
            );
        }

        return ResponseEntity.ok(
                jobs.map(JobResponse::new)
        );
    }

    private UUID getAuthenticatedAccountId() {
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        return (UUID) authentication.getPrincipal();
    }

    private boolean isValidStatus(String status) {
        return switch (status) {
            case "QUEUED",
                 "RUNNING",
                 "RETRY_WAIT",
                 "SUCCEEDED",
                 "DEAD",
                 "CANCELLED" -> true;
            default -> false;
        };
    }

    private String resolvePriority(Integer priority) {
        return switch (priority) {
            case 1 -> "LOW";
            case 2 -> "NORMAL";
            case 3 -> "HIGH";
            case 4 -> "CRITICAL";
            default -> "NORMAL";
        };
    }
}
