# QueuePilot – Reliability Architecture

## 1. Overview

QueuePilot is designed to process background jobs reliably, even when individual components fail.

The reliability architecture focuses on:

- Preventing job loss
- Handling duplicate message delivery
- Recovering from worker crashes
- Retrying failed executions
- Managing execution timeouts
- Coordinating concurrent workers
- Maintaining consistent job state
- Recovering from database and Redis interruptions

The system uses PostgreSQL as its source of truth and Redis Streams as its message transport layer.

## 2. Job Lifecycle

A job moves through the following states:

| State | Description |
|---|---|
| QUEUED | Job is waiting for execution |
| RUNNING | A worker has claimed the job and is executing it |
| RETRY_WAIT | Failed job is waiting for its next retry |
| SUCCEEDED | Job completed successfully |
| FAILED | Job exhausted its retry attempts or encountered a terminal failure |
| CANCELLED | Job execution was cancelled |

### State Transitions

Normal execution:

- QUEUED → RUNNING
- RUNNING → SUCCEEDED
- RUNNING → RETRY_WAIT
- RUNNING → FAILED
- RETRY_WAIT → QUEUED

Cancellation:

- QUEUED → CANCELLED
- RETRY_WAIT → CANCELLED
- RUNNING → CANCELLED, after the worker cooperatively stops execution and records the outcome.

A cancellation request for a RUNNING job does not immediately change its status. The job remains RUNNING with a cancellation request recorded until the worker handles it.

Terminal states are SUCCEEDED, FAILED and CANCELLED.

Terminal jobs cannot be executed again without an explicit manual retry operation where permitted.

## 3. Retry Mechanism

When a job fails, QueuePilot determines whether another execution attempt is permitted.

Retry configuration includes:

- Maximum number of attempts
- Initial retry delay
- Maximum retry delay
- Exponential backoff multiplier
- Retryable and terminal failure categories

The retry delay follows an exponential backoff strategy:

```text
delay = min(initialDelay × multiplier^(attemptNumber - 1), maximumDelay)
```

Jitter is added to retry delays to prevent many failed jobs from retrying simultaneously.

The calculated delay is applied to the job's `available_at` timestamp.

If the failure is retryable and attempts remain, the job transitions to RETRY_WAIT.

If the maximum attempt count is exhausted, or the failure is terminal, the job transitions to FAILED.

Manual retries of eligible FAILED jobs preserve previous attempt history and grant an additional attempt allowance according to the API retry policy.

The attempt counter is never reset during a manual retry.

## 4. Worker Failure Recovery

A worker may crash while processing a job because of:

- Application failure
- Machine shutdown
- Container termination
- Network interruption
- Database connectivity issues

QueuePilot uses execution leases to identify potentially abandoned jobs.

Each worker claim records:

- Job ID
- Worker ID
- Unique claim token
- Claim timestamp
- Lease expiration time
- Execution attempt information

Workers periodically renew their leases and update their heartbeats while executing jobs.

A recovery process identifies jobs with expired leases.

Recovery behavior:

1. Identify a RUNNING job whose lease has expired.
2. Verify that the job still has the same active claim.
3. Atomically invalidate the expired claim and update the execution attempt.
4. Evaluate the retry policy.
5. Move the job to RETRY_WAIT or FAILED.
6. Make eligible jobs available for another execution attempt.

An expired lease does not guarantee that the original worker has stopped executing.

QueuePilot uses claim tokens as fencing identifiers. A worker with an outdated claim token cannot update the job's current execution state.

External operations already in progress may still complete, so handlers must account for possible duplicate side effects.

## 5. Duplicate Message Handling

Redis Streams provides at-least-once message delivery.

A message may be delivered again when:

- A worker crashes before acknowledging it.
- A pending message is reclaimed.
- Queue reconciliation republishes a job event.
- The dispatcher publishes an event again after an uncertain publication outcome.

QueuePilot uses database-backed job claiming to prevent multiple workers from holding the same valid execution claim.

The following rules apply:

1. A Redis message is only a signal that a job may be eligible for execution.
2. PostgreSQL determines whether the job can actually be claimed.
3. A worker must successfully claim the job before executing its handler.
4. Claim creation, attempt creation and attempt-count updates occur atomically.
5. Duplicate messages must not create duplicate attempts for an already active claim.
6. Messages for completed, cancelled or otherwise ineligible jobs must not trigger execution.

Redis messages are acknowledged only after the worker has safely handled the message and persisted the corresponding database outcome, or confirmed that the job is no longer eligible for execution.

If database persistence fails, the worker must not acknowledge the message as successfully handled.

## 6. Transactional Outbox Pattern

QueuePilot uses the transactional outbox pattern to coordinate PostgreSQL and Redis.

When a job is submitted:

1. The job record is inserted into PostgreSQL.
2. An outbox event is inserted into PostgreSQL.
3. Both operations occur in the same database transaction.
4. The outbox dispatcher claims eligible unpublished events.
5. The dispatcher publishes events to Redis Streams.
6. Successfully published events are marked as published.

The dispatcher uses database-backed leases or row locking to coordinate multiple dispatcher instances.

If Redis is unavailable, the outbox event remains available for later publication.

If the dispatcher crashes after publishing but before marking an event as published, the event may be published again.

This is expected behavior. Workers must safely handle duplicate delivery.

PostgreSQL remains the authoritative record of job and publication state.

## 7. Idempotency

QueuePilot supports idempotency at multiple levels.

### Job submission idempotency

An idempotency key allows a client to retry a submission request without unintentionally creating multiple job records.

Idempotency keys are unique within an account.

Repeated requests using the same key and equivalent request return the existing job.

Reusing the same key with a different request returns a conflict response.

### Execution coordination

Database-backed claims and unique attempt numbers prevent duplicate concurrent execution attempts for the same job claim.

Claim tokens prevent stale workers from modifying a newer execution's database state.

### External side-effect limitations

External side effects such as sending emails, generating remote resources or delivering webhooks may still happen more than once if a worker crashes after the external operation succeeds but before recording success.

QueuePilot does not guarantee exactly-once external execution.

Handlers should use downstream idempotency keys where supported and implement safe duplicate handling wherever possible.

## 8. Timeout Management

Jobs can define an execution timeout.

If execution exceeds the configured timeout:

- The execution is marked as timed out.
- The attempt is recorded with TIMED_OUT status.
- The worker attempts cooperative cancellation of the operation.
- The retry policy is evaluated.
- The job transitions to RETRY_WAIT or FAILED as appropriate.

Java thread interruption alone cannot guarantee that an external operation has stopped.

Handlers must use:

- Bounded network connection and response timeouts.
- Cooperative cancellation where possible.
- Resource cleanup.
- Execution limits appropriate to the handler.

A timed-out worker must not update job state using an outdated claim token.

## 9. Queue Reconciliation

QueuePilot periodically compares PostgreSQL job state with Redis queue publication and processing activity.

The reconciliation process identifies:

- Eligible queued jobs without an effective queue delivery.
- Outbox events that remain unpublished.
- Outbox events with expired dispatcher leases.
- Jobs whose execution leases have expired.
- Jobs stuck in inconsistent processing states.

Recovery behavior:

1. Identify the inconsistency using PostgreSQL as the source of truth.
2. Verify that the job remains eligible for execution.
3. Recover expired claims where necessary.
4. Republish or recreate delivery notifications when required.
5. Record recovery actions and failures.
6. Allow workers to claim eligible jobs through the normal execution pipeline.

Reconciliation must be safe to run repeatedly.

It must not create duplicate job records or bypass normal database-backed execution claiming.

Redis publication state alone does not determine whether a job has completed. PostgreSQL remains authoritative throughout reconciliation.

## 10. Scheduling Reliability

Scheduled jobs use the same execution pipeline as manually submitted jobs.

To prevent duplicate scheduled executions:

- Schedule processing occurs within database transactions.
- The generated job and schedule advancement are persisted atomically.
- Each scheduled occurrence is identified by its schedule ID and intended execution time.
- A unique database constraint prevents duplicate jobs for the same scheduled occurrence.
- Scheduler instances coordinate through database-backed locking.

If the scheduler crashes, unprocessed due schedules remain available for recovery.

Pausing or cancelling a schedule prevents future job generation but does not automatically cancel jobs already generated.

## 11. Reliability Guarantees

QueuePilot aims to provide:

- Durable job persistence
- At-least-once message delivery
- Database-backed execution coordination
- Configurable retry policies
- Worker crash recovery
- Duplicate message protection
- Idempotent job submission
- Persistent scheduling
- Execution history and failure visibility
- Recovery through reconciliation
- Protection against stale worker database updates

The system does not guarantee exactly-once execution of external side effects.

Its reliability model prioritizes durable job state, recoverable execution and safe handling of duplicate delivery.