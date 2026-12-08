
package com.queuepilot.service;

import com.queuepilot.entity.Job;
import com.queuepilot.handler.JobHandler;
import com.queuepilot.handler.JobHandlerRegistry;
import com.queuepilot.metrics.JobMetrics;

import org.springframework.beans.factory.annotation.Value;
import org.springframework.scheduling.TaskScheduler;
import org.springframework.stereotype.Service;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.atomic.AtomicBoolean;

@Service
public class JobExecutionService {

    private final JobClaimService jobClaimService;
    private final JobHandlerRegistry jobHandlerRegistry;
    private final JobExecutionResultService jobExecutionResultService;
    private final JobLeaseRenewalService jobLeaseRenewalService;
    private final TaskScheduler taskScheduler;
    private final JobMetrics jobMetrics;

    @Value("${queuepilot.worker.lease-duration:PT5M}")
    private Duration leaseDuration = Duration.ofMinutes(5);

    @Value("${queuepilot.worker.heartbeat-interval:PT1M}")
    private Duration heartbeatInterval = Duration.ofMinutes(1);

    public JobExecutionService(
            JobClaimService jobClaimService,
            JobHandlerRegistry jobHandlerRegistry,
            JobExecutionResultService jobExecutionResultService,
            JobLeaseRenewalService jobLeaseRenewalService,
            TaskScheduler taskScheduler,
            JobMetrics jobMetrics
    ) {
        this.jobClaimService = jobClaimService;
        this.jobHandlerRegistry = jobHandlerRegistry;
        this.jobExecutionResultService = jobExecutionResultService;
        this.jobLeaseRenewalService = jobLeaseRenewalService;
        this.taskScheduler = taskScheduler;
        this.jobMetrics = jobMetrics;
    }

    public JobExecutionOutcome executeJob(UUID jobId, String workerId) {

        validateHeartbeatConfiguration();

        Optional<Job> claimedJob = jobClaimService.claimJobById(
                jobId,
                workerId,
                leaseDuration
        );

        if (claimedJob.isEmpty()) {
            return JobExecutionOutcome.NOT_CLAIMED;
        }

        long executionStartedAt = System.nanoTime();

        Job job = claimedJob.get();
        UUID claimToken = job.getClaimToken();

        AtomicBoolean leaseLost = new AtomicBoolean(false);

        ScheduledFuture<?> heartbeatTask = startHeartbeat(
                job.getId(),
                claimToken,
                leaseLost
        );

        Map<String, Object> result;

        try {
            JobHandler handler =
                    jobHandlerRegistry.getHandler(job.getJobType());

            result = handler.execute(job);

            if (result == null) {
                throw new IllegalStateException(
                        "Job handler returned a null result"
                );
            }

        } catch (Exception exception) {

            cancelHeartbeat(heartbeatTask);

            if (leaseLost.get()) {
                recordExecution("lease_lost", executionStartedAt);
                return JobExecutionOutcome.LEASE_LOST;
            }

            jobExecutionResultService.markFailed(
                    job.getId(),
                    claimToken,
                    exception
            );

            recordExecution("failed", executionStartedAt);

            return JobExecutionOutcome.FAILED;
        }

        cancelHeartbeat(heartbeatTask);

        if (leaseLost.get()) {
            recordExecution("lease_lost", executionStartedAt);
            return JobExecutionOutcome.LEASE_LOST;
        }

        jobExecutionResultService.markSucceeded(
                job.getId(),
                claimToken,
                result
        );

        recordExecution("succeeded", executionStartedAt);

        return JobExecutionOutcome.SUCCEEDED;
    }

    private void recordExecution(String outcome, long startedAt) {
        long durationNanos = System.nanoTime() - startedAt;

        jobMetrics.recordExecution(outcome, durationNanos);
    }

    private ScheduledFuture<?> startHeartbeat(
            UUID jobId,
            UUID claimToken,
            AtomicBoolean leaseLost
    ) {
        return taskScheduler.scheduleAtFixedRate(
                () -> {
                    try {
                        boolean renewed =
                                jobLeaseRenewalService.renewLease(
                                        jobId,
                                        claimToken,
                                        leaseDuration
                                );

                        if (!renewed) {
                            leaseLost.set(true);
                        }

                    } catch (RuntimeException exception) {
                        leaseLost.set(true);
                    }
                },
                Instant.now().plus(heartbeatInterval),
                heartbeatInterval
        );
    }

    private void cancelHeartbeat(ScheduledFuture<?> heartbeatTask) {
        if (heartbeatTask != null) {
            heartbeatTask.cancel(false);
        }
    }

    private void validateHeartbeatConfiguration() {
        if (leaseDuration == null
                || leaseDuration.isZero()
                || leaseDuration.isNegative()) {
            throw new IllegalStateException(
                    "Worker lease duration must be positive"
            );
        }

        if (heartbeatInterval == null
                || heartbeatInterval.isZero()
                || heartbeatInterval.isNegative()) {
            throw new IllegalStateException(
                    "Worker heartbeat interval must be positive"
            );
        }

        if (!heartbeatInterval.minus(leaseDuration).isNegative()) {
            throw new IllegalStateException(
                    "Heartbeat interval must be shorter than lease duration"
            );
        }
    }
}
