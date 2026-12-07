
package com.queuepilot.entity;

import org.junit.jupiter.api.Test;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

class JobTest {

    private Job createJob(int maxAttempts) {
        Account account = new Account("Job Lifecycle Test Account");

        return new Job(
                account,
                "EMAIL",
                "QUEUED",
                Map.of("to", "test@example.com"),
                2,
                null,
                maxAttempts,
                300,
                Instant.now()
        );
    }

    private UUID claimJob(Job job) {
        UUID claimToken = UUID.randomUUID();
        Instant claimedAt = Instant.now();

        job.claim(
                "worker-test",
                claimToken,
                claimedAt,
                claimedAt.plusSeconds(300)
        );

        return claimToken;
    }

    @Test
    void shouldMarkRunningJobAsSucceeded() {
        Job job = createJob(3);
        UUID claimToken = claimJob(job);

        Instant completedAt = Instant.now();
        Map<String, Object> result = Map.of("message", "Email sent");

        job.markSucceeded(claimToken, result, completedAt);

        assertThat(job.getStatus()).isEqualTo("SUCCEEDED");
        assertThat(job.getResult()).isEqualTo(result);
        assertThat(job.getLastError()).isNull();
        assertThat(job.getCompletedAt()).isEqualTo(completedAt);
        assertThat(job.getWorkerId()).isNull();
        assertThat(job.getClaimToken()).isNull();
        assertThat(job.getLeaseExpiresAt()).isNull();
    }

    @Test
    void shouldMoveFailedJobToRetryWaitWhenAttemptsRemain() {
        Job job = createJob(3);
        UUID claimToken = claimJob(job);

        Instant failedAt = Instant.now();
        Instant retryAt = failedAt.plusSeconds(30);

        job.markFailed(
                claimToken,
                "Temporary email provider failure",
                failedAt,
                retryAt
        );

        assertThat(job.getStatus()).isEqualTo("RETRY_WAIT");
        assertThat(job.getLastError())
                .isEqualTo("Temporary email provider failure");
        assertThat(job.getAvailableAt()).isEqualTo(retryAt);
        assertThat(job.getCompletedAt()).isNull();
        assertThat(job.getWorkerId()).isNull();
        assertThat(job.getClaimToken()).isNull();
    }

    @Test
    void shouldMarkJobDeadWhenAttemptsAreExhausted() {
        Job job = createJob(1);
        UUID claimToken = claimJob(job);

        Instant failedAt = Instant.now();

        job.markFailed(
                claimToken,
                "Email provider unavailable",
                failedAt,
                null
        );

        assertThat(job.getStatus()).isEqualTo("DEAD");
        assertThat(job.getLastError())
                .isEqualTo("Email provider unavailable");
        assertThat(job.getCompletedAt()).isEqualTo(failedAt);
        assertThat(job.getWorkerId()).isNull();
        assertThat(job.getClaimToken()).isNull();
    }

    @Test
    void shouldRejectCompletionWithIncorrectClaimToken() {
        Job job = createJob(3);
        claimJob(job);

        assertThatThrownBy(() ->
                job.markSucceeded(
                        UUID.randomUUID(),
                        Map.of("message", "Email sent"),
                        Instant.now()
                )
        )
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Claim token does not match the active job claim");
    }

    @Test
    void shouldRejectCompletionWhenJobIsNotRunning() {
        Job job = createJob(3);

        assertThatThrownBy(() ->
                job.markSucceeded(
                        UUID.randomUUID(),
                        Map.of("message", "Email sent"),
                        Instant.now()
                )
        )
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Only running jobs can complete execution");
    }

    @Test
    void shouldRejectStaleWorkerCompletionAfterLeaseRecovery() {
        Job job = createJob(3);
        UUID originalClaimToken = claimJob(job);

        Instant recoveredAt = Instant.now();

        // Simulate lease recovery.
        job.markFailed(
                originalClaimToken,
                "Job execution lease expired before completion",
                recoveredAt,
                recoveredAt.plusSeconds(5)
        );

        // The original worker attempts to report success.
        assertThatThrownBy(() ->
                job.markSucceeded(
                        originalClaimToken,
                        Map.of("message", "Late success"),
                        Instant.now()
                )
        )
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Only running jobs can complete execution");

        assertThat(job.getStatus()).isEqualTo("RETRY_WAIT");
        assertThat(job.getClaimToken()).isNull();
    }

    
    @Test
        void shouldRenewActiveJobLease() {
        Job job = createJob(3);
        UUID claimToken = claimJob(job);

        Instant heartbeatAt = Instant.now().plusSeconds(10);
        Instant newLeaseExpiresAt = heartbeatAt.plusSeconds(300);

        job.renewLease(
                claimToken,
                heartbeatAt,
                newLeaseExpiresAt
        );

        assertThat(job.getHeartbeatAt()).isEqualTo(heartbeatAt);
        assertThat(job.getLeaseExpiresAt()).isEqualTo(newLeaseExpiresAt);
        assertThat(job.getStatus()).isEqualTo("RUNNING");
        assertThat(job.getClaimToken()).isEqualTo(claimToken);
        }

        @Test
        void shouldRejectLeaseRenewalWithIncorrectClaimToken() {
        Job job = createJob(3);
        claimJob(job);

        Instant heartbeatAt = Instant.now();

        assertThatThrownBy(() ->
                job.renewLease(
                        UUID.randomUUID(),
                        heartbeatAt,
                        heartbeatAt.plusSeconds(300)
                )
        )
                .isInstanceOf(IllegalStateException.class)
                .hasMessage(
                        "Claim token does not match the active job claim"
                );
        }

        @Test
        void shouldRejectLeaseRenewalAfterExpiration() {
        Job job = createJob(3);
        UUID claimToken = claimJob(job);

        Instant expiredAt = job.getLeaseExpiresAt().plusSeconds(1);

        assertThatThrownBy(() ->
                job.renewLease(
                        claimToken,
                        expiredAt,
                        expiredAt.plusSeconds(300)
                )
        )
                .isInstanceOf(IllegalStateException.class)
                .hasMessage("Cannot renew an expired lease");
        }

    
}
