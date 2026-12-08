
package com.queuepilot.service;

import static org.mockito.Mockito.doReturn;

import com.queuepilot.entity.Job;
import com.queuepilot.handler.JobHandler;
import com.queuepilot.handler.JobHandlerRegistry;
import com.queuepilot.metrics.JobMetrics;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import org.springframework.scheduling.TaskScheduler;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.ScheduledFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.eq;

import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class JobExecutionServiceTest {

    @Mock
    private JobClaimService jobClaimService;

    @Mock
    private JobHandlerRegistry jobHandlerRegistry;

    @Mock
    private JobExecutionResultService jobExecutionResultService;

    @Mock
    private JobLeaseRenewalService jobLeaseRenewalService;

    @Mock
    private TaskScheduler taskScheduler;

    @Mock
    private JobHandler jobHandler;

    @Mock
    private Job job;

    @Mock
    private JobMetrics jobMetrics;

    @Mock
    private ScheduledFuture<?> heartbeatFuture;

    @InjectMocks
    private JobExecutionService jobExecutionService;

    private UUID jobId;
    private UUID claimToken;
    private String workerId;

    @BeforeEach
    void setUp() {
        jobId = UUID.randomUUID();
        claimToken = UUID.randomUUID();
        workerId = "worker-1";
    }

    private void stubClaimedJob() {
        when(job.getId()).thenReturn(jobId);
        when(job.getClaimToken()).thenReturn(claimToken);
        when(job.getJobType()).thenReturn("EMAIL");

        when(jobClaimService.claimJobById(
                eq(jobId),
                eq(workerId),
                any(Duration.class)
        )).thenReturn(Optional.of(job));

        when(jobHandlerRegistry.getHandler("EMAIL"))
                .thenReturn(jobHandler);
    }

    private void stubHeartbeatScheduler() {
        doReturn(heartbeatFuture)
                .when(taskScheduler)
                .scheduleAtFixedRate(
                        any(Runnable.class),
                        any(Instant.class),
                        any(Duration.class)
                );
    }

    @Test
    void shouldExecuteJobAndMarkItSucceeded() throws Exception {

        Map<String, Object> result = Map.of(
                "status", "ACCEPTED"
        );

        stubClaimedJob();
        stubHeartbeatScheduler();

        when(jobHandler.execute(job)).thenReturn(result);

        JobExecutionOutcome outcome =
                jobExecutionService.executeJob(jobId, workerId);

        assertEquals(
                JobExecutionOutcome.SUCCEEDED,
                outcome
        );

        verify(jobExecutionResultService).markSucceeded(
                jobId,
                claimToken,
                result
        );

        verify(jobExecutionResultService, never())
                .markFailed(any(), any(), any());

        verify(jobMetrics).recordExecution(
                eq("succeeded"),
                anyLong()
        );

        verify(heartbeatFuture).cancel(false);
    }

    @Test
    void shouldMarkJobFailedWhenHandlerThrowsException()
            throws Exception {

        RuntimeException exception = new RuntimeException(
                "Handler execution failed"
        );

        stubClaimedJob();
        stubHeartbeatScheduler();

        when(jobHandler.execute(job)).thenThrow(exception);

        JobExecutionOutcome outcome =
                jobExecutionService.executeJob(jobId, workerId);

        assertEquals(
                JobExecutionOutcome.FAILED,
                outcome
        );

        verify(jobExecutionResultService).markFailed(
                jobId,
                claimToken,
                exception
        );

        verify(jobExecutionResultService, never())
                .markSucceeded(any(), any(), any());

        verify(jobMetrics).recordExecution(
                eq("failed"),
                anyLong()
        );

        verify(heartbeatFuture).cancel(false);
    }

    @Test
    void shouldReturnNotClaimedWhenJobCannotBeClaimed() {

        when(jobClaimService.claimJobById(
                eq(jobId),
                eq(workerId),
                any(Duration.class)
        )).thenReturn(Optional.empty());

        JobExecutionOutcome outcome =
                jobExecutionService.executeJob(jobId, workerId);

        assertEquals(
                JobExecutionOutcome.NOT_CLAIMED,
                outcome
        );

        verify(jobHandlerRegistry, never()).getHandler(any());

        verify(taskScheduler, never()).scheduleAtFixedRate(
                any(Runnable.class),
                any(Instant.class),
                any(Duration.class)
        );

        verify(jobExecutionResultService, never())
                .markSucceeded(any(), any(), any());

        verify(jobExecutionResultService, never())
                .markFailed(any(), any(), any());

        verify(jobMetrics, never())
                .recordExecution(any(), anyLong());
    }

    @Test
    void shouldMarkJobFailedWhenHandlerReturnsNull()
            throws Exception {

        stubClaimedJob();
        stubHeartbeatScheduler();

        when(jobHandler.execute(job)).thenReturn(null);

        JobExecutionOutcome outcome =
                jobExecutionService.executeJob(jobId, workerId);

        assertEquals(
                JobExecutionOutcome.FAILED,
                outcome
        );

        verify(jobExecutionResultService).markFailed(
                eq(jobId),
                eq(claimToken),
                any(IllegalStateException.class)
        );

        verify(jobExecutionResultService, never())
                .markSucceeded(any(), any(), any());

        verify(jobMetrics).recordExecution(
                eq("failed"),
                anyLong()
        );

        verify(heartbeatFuture).cancel(false);
    }

    @Test
    void shouldScheduleHeartbeatWhileHandlerExecutes()
            throws Exception {

        Map<String, Object> result = Map.of(
                "status", "ACCEPTED"
        );

        stubClaimedJob();
        stubHeartbeatScheduler();

        when(jobHandler.execute(job)).thenReturn(result);

        jobExecutionService.executeJob(jobId, workerId);

        verify(taskScheduler).scheduleAtFixedRate(
                any(Runnable.class),
                any(Instant.class),
                eq(Duration.ofMinutes(1))
        );

        verify(jobClaimService).claimJobById(
                jobId,
                workerId,
                Duration.ofMinutes(5)
        );
    }

    @Test
    void shouldReturnLeaseLostWhenHeartbeatRenewalFails()
            throws Exception {

        stubClaimedJob();

        ArgumentCaptor<Runnable> heartbeatCaptor =
                ArgumentCaptor.forClass(Runnable.class);

        doReturn(heartbeatFuture)
                .when(taskScheduler)
                .scheduleAtFixedRate(
                        heartbeatCaptor.capture(),
                        any(Instant.class),
                        any(Duration.class)
                );

        when(jobLeaseRenewalService.renewLease(
                jobId,
                claimToken,
                Duration.ofMinutes(5)
        )).thenReturn(false);

        doAnswer(invocation -> {
            heartbeatCaptor.getValue().run();

            return Map.of("status", "ACCEPTED");
        }).when(jobHandler).execute(job);

        JobExecutionOutcome outcome =
                jobExecutionService.executeJob(jobId, workerId);

        assertEquals(
                JobExecutionOutcome.LEASE_LOST,
                outcome
        );

        verify(jobLeaseRenewalService).renewLease(
                jobId,
                claimToken,
                Duration.ofMinutes(5)
        );

        verify(jobExecutionResultService, never())
                .markSucceeded(any(), any(), any());

        verify(jobExecutionResultService, never())
                .markFailed(any(), any(), any());

        verify(jobMetrics).recordExecution(
                eq("lease_lost"),
                anyLong()
        );

        verify(heartbeatFuture).cancel(false);
    }

    @Test
    void shouldCancelHeartbeatAfterSuccessfulExecution()
            throws Exception {

        stubClaimedJob();
        stubHeartbeatScheduler();

        when(jobHandler.execute(job))
                .thenReturn(Map.of("status", "ACCEPTED"));

        jobExecutionService.executeJob(jobId, workerId);

        verify(heartbeatFuture).cancel(false);
    }
}
