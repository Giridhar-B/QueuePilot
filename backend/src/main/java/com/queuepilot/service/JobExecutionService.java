
package com.queuepilot.service;

import com.queuepilot.entity.Job;
import com.queuepilot.handler.JobHandler;
import com.queuepilot.handler.JobHandlerRegistry;

import org.springframework.stereotype.Service;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

@Service
public class JobExecutionService {

    private final JobClaimService jobClaimService;
    private final JobHandlerRegistry jobHandlerRegistry;
    private final JobExecutionResultService jobExecutionResultService;

    public JobExecutionService(
            JobClaimService jobClaimService,
            JobHandlerRegistry jobHandlerRegistry,
            JobExecutionResultService jobExecutionResultService
    ) {
        this.jobClaimService = jobClaimService;
        this.jobHandlerRegistry = jobHandlerRegistry;
        this.jobExecutionResultService = jobExecutionResultService;
    }

    public JobExecutionOutcome executeJob(
            UUID jobId,
            String workerId
    ) {

        Optional<Job> claimedJob = jobClaimService.claimJobById(
                jobId,
                workerId,
                Duration.ofMinutes(5)
        );

        if (claimedJob.isEmpty()) {
            return JobExecutionOutcome.NOT_CLAIMED;
        }

        Job job = claimedJob.get();
        UUID claimToken = job.getClaimToken();

        Map<String, Object> result;

        try {
            JobHandler handler = jobHandlerRegistry.getHandler(
                    job.getJobType()
            );

            result = handler.execute(job);

            if (result == null) {
                throw new IllegalStateException(
                        "Job handler returned a null result"
                );
            }

        } catch (Exception exception) {

            jobExecutionResultService.markFailed(
                    job.getId(),
                    claimToken,
                    exception
            );

            return JobExecutionOutcome.FAILED;
        }

        jobExecutionResultService.markSucceeded(
                job.getId(),
                claimToken,
                result
        );

        return JobExecutionOutcome.SUCCEEDED;
    }
}
