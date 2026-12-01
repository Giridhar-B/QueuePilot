
package com.queuepilot.controller;

import com.queuepilot.dto.request.JobSubmissionRequest;
import com.queuepilot.dto.response.JobSubmissionResponse;
import com.queuepilot.entity.Job;
import com.queuepilot.service.JobSubmissionService;

import jakarta.validation.Valid;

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

    public JobController(JobSubmissionService jobSubmissionService) {
        this.jobSubmissionService = jobSubmissionService;
    }

    @PostMapping
    public ResponseEntity<JobSubmissionResponse> submitJob(
            @Valid @RequestBody JobSubmissionRequest request,
            @RequestHeader(value = "Idempotency-Key", required = false)
            String idempotencyKey
    ) {
        Authentication authentication =
                SecurityContextHolder.getContext().getAuthentication();

        UUID accountId = (UUID) authentication.getPrincipal();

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
