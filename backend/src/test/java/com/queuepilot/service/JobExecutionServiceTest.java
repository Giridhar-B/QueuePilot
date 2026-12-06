
package com.queuepilot.service;

import com.queuepilot.entity.Job;
import com.queuepilot.handler.JobHandler;
import com.queuepilot.handler.JobHandlerRegistry;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;

import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;

import java.time.Duration;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;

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
    private JobHandler jobHandler;

    @Mock
    private Job job;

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

    @Test
    void shouldExecuteJobAndMarkItSucceeded() throws Exception {

        Map<String, Object> result = Map.of(
                "status", "ACCEPTED"
        );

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
    }

    @Test
    void shouldMarkJobFailedWhenHandlerThrowsException()
            throws Exception {

        RuntimeException exception = new RuntimeException(
                "Handler execution failed"
        );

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

        verify(jobExecutionResultService, never())
                .markSucceeded(any(), any(), any());

        verify(jobExecutionResultService, never())
                .markFailed(any(), any(), any());
    }

    @Test
    void shouldMarkJobFailedWhenHandlerReturnsNull()
            throws Exception {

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

        when(jobHandler.execute(job)).thenReturn(null);

        JobExecutionOutcome outcome =
                jobExecutionService.executeJob(jobId, workerId);

        assertEquals(
                JobExecutionOutcome.FAILED,
                outcome
        );

        verify(jobExecutionResultService)
                .markFailed(
                        eq(jobId),
                        eq(claimToken),
                        any(IllegalStateException.class)
                );

        verify(jobExecutionResultService, never())
                .markSucceeded(any(), any(), any());
    }

    
}
