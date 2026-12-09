# QueuePilot – Reliability Architecture

## 1. Overview

QueuePilot is designed to process background jobs reliably in a distributed worker environment.

The system uses PostgreSQL as the source of truth for job state and Redis Streams as the messaging layer for distributing work to workers.

Its reliability mechanisms include:

- Atomic job claiming using PostgreSQL row-level locking.
- Transactional outbox publishing.
- Redis Streams consumer groups.
- Worker heartbeats and lease renewal.
- Automatic recovery of jobs with expired leases.
- Retry scheduling with exponential backoff.
- Claim-token validation to prevent stale workers from updating job state.
- Idempotent job submission using client-provided idempotency keys.
- Pending-message recovery using Redis `XCLAIM`.
- Graceful worker shutdown with in-flight job draining.
- Terminal `DEAD` status for exhausted or non-retryable jobs.

QueuePilot provides **at-least-once job processing semantics**. It does not guarantee exactly-once execution of external side effects.

PostgreSQL determines whether a job is eligible for execution. Redis messages act as notifications that work may be available.

## 2. Job Lifecycle

A job moves through the following states:

| State | Description |
|---|---|
| `QUEUED` | Job has been accepted and is waiting for execution. |
| `RUNNING` | A worker has claimed the job and is processing it. |
| `RETRY_WAIT` | Execution failed, and the job is waiting for its next retry. |
| `SUCCEEDED` | Job execution completed successfully. |
| `DEAD` | The job exhausted its configured retry attempts or encountered a non-retryable failure. |
| `CANCELLED` | Terminal cancellation state supported by the data model. |

The typical execution flow is:

1. A client submits a job through the API.
2. The job is persisted in PostgreSQL.
3. An outbox event is created in the same database transaction.
4. The outbox publisher publishes the event to Redis Streams.
5. A worker receives the message and attempts to claim the job.
6. PostgreSQL atomically grants the claim to one worker.
7. The worker executes the appropriate handler.
8. The job is marked `SUCCEEDED`, scheduled for retry, or moved to `DEAD`, depending on the result.

PostgreSQL determines whether a job is eligible for execution. Receiving a Redis message does not independently authorize a worker to execute a job.

## 3. Retry Mechanism

QueuePilot supports configurable retry attempts for failed jobs.

When a retryable execution fails:

1. The worker records the failure.
2. The system checks whether the job has remaining attempts.
3. If attempts remain, the job transitions to `RETRY_WAIT`.
4. A `JOB_RETRY_SCHEDULED` outbox event is created.
5. The outbox publisher publishes the event to Redis Streams.
6. The job becomes eligible for another execution when its next availability time is reached.

The retry delay uses exponential backoff:

```text
delay = min(5 × 2^(attemptNumber - 1), 300) seconds
```

The configured policy uses:

- Initial delay: 5 seconds.
- Backoff multiplier: 2.
- Maximum delay: 300 seconds.
- Jitter: Not implemented.

The initial retry delays are:

| Retry attempt | Delay |
|---|---:|
| 1 | 5 seconds |
| 2 | 10 seconds |
| 3 | 20 seconds |
| 4 | 40 seconds |
| Subsequent retries | Doubles up to 300 seconds |

A `NonRetryableJobException` bypasses the normal retry process and causes the job to enter the terminal `DEAD` state.

When the configured maximum number of attempts is exhausted, the job is also moved to `DEAD`, with its last error retained in PostgreSQL.

The `DEAD` status represents application-level dead-letter handling. A separate Redis dead-letter stream is not implemented.

## 4. Worker Failure Recovery

Workers may fail while processing jobs because of container termination, process crashes, machine failures, or unexpected runtime errors.

QueuePilot uses database-backed leases and worker heartbeats to detect jobs whose workers are no longer maintaining execution ownership.

### 4.1 Lease-based Recovery

When a worker claims a job:

1. The job transitions to `RUNNING`.
2. The system records the worker's claim information and lease expiration.
3. The worker periodically renews its lease through heartbeats while processing.
4. If the worker stops renewing the lease, the lease eventually expires.
5. The recovery process identifies jobs with expired leases.
6. The expired execution is recovered, and the job is made eligible for another attempt, subject to its retry policy.
7. If another attempt is permitted, a retry event is scheduled through the transactional outbox and published to Redis Streams.
8. If the maximum number of attempts has been exhausted, the job transitions to `DEAD`.

This allows another worker to continue processing jobs abandoned by failed workers without requiring the original API client to resubmit them.

### 4.2 Live Docker Worker-Crash Demonstration

A live recovery test was performed using Docker Compose:

1. A worker claimed a job and began processing it.
2. The active worker container was terminated while the job was executing.
3. The job remained recorded as `RUNNING` in PostgreSQL while its lease was still active.
4. A replacement worker was started.
5. The recovery process detected the expired lease and recovered the job.
6. The job was scheduled for another attempt through the outbox and Redis Streams.
7. The replacement worker successfully completed the job.

The recovery logs included:

```text
Recovered 1 expired job lease(s)
```

The observed final result was:

| Metric | Result |
|---|---|
| Initial status | `RUNNING` |
| Initial attempt count | 1 |
| Recovery | Successful |
| Final attempt count | 2 |
| Final HTTP status | 200 |
| Webhook result | DELIVERED |
| Final job status | `SUCCEEDED` |

The job ultimately reached `SUCCEEDED`, with its webhook request returning HTTP 200.

**External side-effect caveat:** The original webhook request may already have reached the destination before the worker was terminated. Consequently, the retry could cause the webhook to be delivered more than once. The demonstration validates job recovery, not exactly-once webhook delivery.

The complete test procedure and observed results are documented in [Live Docker Worker-Crash Recovery](live-crash-recovery.md).

### 4.3 Claim-token Protection

QueuePilot uses claim tokens to protect job state transitions from stale workers.

When a worker claims a job, it receives a claim token associated with that execution attempt. Database updates are validated against the current claim token.

If a lease expires and another worker claims the job, the previous worker's claim token is no longer valid. This prevents the stale worker from incorrectly updating the current database state.

Claim-token validation protects database state; it cannot guarantee that an old worker has stopped performing an external operation.

## 5. Duplicate Message Handling

Redis Streams provides at-least-once message delivery. Consequently, a message may be delivered more than once.

QueuePilot does not rely on Redis message delivery alone to determine whether a job should execute.

Before processing a message, the worker checks the corresponding job state in PostgreSQL and attempts to claim the job through the database claim mechanism.

The claim operation uses PostgreSQL row-level locking with:

```sql
FOR UPDATE SKIP LOCKED
```

This prevents competing workers from successfully claiming the same eligible job concurrently through the normal claim path.

Messages that refer to jobs that are already completed, currently claimed, or otherwise ineligible are handled according to the job's current database state rather than being treated as new work.

### 5.1 Redis Pending-message Recovery

If a worker consumes a Redis message but fails before acknowledging it, the message can remain in the consumer group's pending entries list.

QueuePilot supports recovery of idle pending messages using Redis `XCLAIM`.

The recovery process:

1. Inspects pending messages.
2. Identifies messages that have remained idle beyond the configured threshold.
3. Reclaims eligible messages using `XCLAIM`.
4. Passes reclaimed messages through the normal job-processing and database-claiming pipeline.

PostgreSQL remains authoritative during this process. Reclaiming a Redis message does not automatically mean the associated job is eligible for execution.

Redis pending-message recovery and PostgreSQL lease recovery address different failure scenarios:

| Mechanism | Responsibility |
|---|---|
| PostgreSQL lease recovery | Recovers jobs whose workers stopped renewing their execution leases. |
| Redis `XCLAIM` | Reclaims unacknowledged messages left in a consumer group's pending entries list. |

Both mechanisms help the system recover from worker failures without treating Redis as the source of truth for job state.

## 6. Transactional Outbox Pattern

QueuePilot uses the transactional outbox pattern to avoid inconsistencies between database transactions and Redis message publishing.

Without an outbox, a failure could occur after a job is committed to PostgreSQL but before its corresponding message is published to Redis.

The outbox addresses this problem.

### 6.1 Job Submission Flow

When a client submits a job:

1. The job record is inserted into PostgreSQL.
2. The corresponding outbox event is inserted in the same database transaction.
3. Both changes commit atomically.
4. A background publisher retrieves unpublished outbox events.
5. The publisher claims eligible events using database lease information.
6. The publisher sends the events to Redis Streams.
7. Successfully published events are marked as published.

If the database transaction fails, neither the job nor its outbox event is committed.

### 6.2 Duplicate Publishing

A publisher may successfully send an event to Redis but crash before marking that event as published in PostgreSQL.

In this situation, the event may be published again after recovery.

This is an expected characteristic of the outbox pattern. Consumers must tolerate duplicate notifications, and QueuePilot uses PostgreSQL job-state validation and atomic claiming to prevent duplicate concurrent claims through the normal processing path.

The outbox provides reliable publication intent, not exactly-once message delivery.

## 7. Idempotency and Execution Safety

### 7.1 Idempotent Job Submission

QueuePilot supports client-provided idempotency keys for job submission.

The idempotency key is unique within an account.

When a client submits a request with an existing idempotency key:

- If the new request is equivalent to the original request, QueuePilot returns the existing job instead of creating another one.
- If the request differs, QueuePilot returns HTTP `409 Conflict`.

Request equivalence considers the job type, payload, priority, maximum attempts, timeout, and availability time when provided.

This prevents accidental duplicate job creation when clients retry API requests after network failures or uncertain responses.

### 7.2 Execution Semantics

QueuePilot provides at-least-once execution semantics.

A worker may perform an external operation and fail before successfully recording the result in PostgreSQL. The system may then retry the job.

For example, a webhook endpoint may receive a request even though the worker crashes before recording successful completion.

A subsequent retry could send the webhook again.

Therefore, external handlers should use idempotency mechanisms where possible, such as:

- Passing a stable idempotency key to downstream APIs.
- Using unique request identifiers.
- Making repeated operations safe.
- Checking downstream state before performing non-idempotent actions.

QueuePilot's database claim-token mechanism protects internal job-state transitions, but it does not provide exactly-once guarantees for external side effects.

## 8. Execution Timeouts and Leases

QueuePilot uses leases to track active job ownership.

A worker periodically renews its lease while processing a job. If renewal stops, the lease eventually expires and the recovery process can make the job eligible for another attempt.

The `timeoutSeconds` field is part of the job data model and is accepted during job submission.

However, per-job timeout enforcement is not fully implemented in the handlers. The webhook handler currently uses a fixed HTTP request timeout of 15 seconds rather than dynamically enforcing each job's configured `timeoutSeconds` value.

A lease expiration and an execution timeout are different concepts:

- **Execution timeout:** Limits how long an individual handler operation is allowed to run.
- **Lease expiration:** Indicates that a worker has stopped maintaining ownership of a running job.

An expired lease does not guarantee that the previous worker or an external operation has physically stopped.

For example, an HTTP request initiated by a worker may already have reached its destination even if the worker subsequently loses its lease.

This is another reason external operations should be designed to tolerate retries and duplicate requests.

## 9. Database and Redis Responsibilities

QueuePilot separates durable job state from message distribution.

| Component | Responsibility |
|---|---|
| PostgreSQL | Authoritative job state, attempts, claim ownership, leases, retry availability, idempotency records, and outbox events. |
| Redis Streams | Job notifications and distribution to worker consumer groups. |
| Outbox publisher | Publishes committed database events to Redis Streams. |
| Worker | Claims eligible jobs, executes handlers, renews leases, and records execution outcomes. |
| Recovery process | Detects expired job leases and makes abandoned jobs eligible for recovery. |

PostgreSQL is the source of truth for job eligibility and execution state.

Redis improves work distribution but is not the authoritative record of whether a job has completed.

A general-purpose reconciliation service that continuously rebuilds or reconciles all Redis stream entries against PostgreSQL is not currently implemented.

## 10. Scheduling Scope

QueuePilot supports delayed job availability through the job's availability timestamp and retry scheduling.

The outbox publisher and worker processing flow respect job availability.

The data model also contains scheduling-related structures, but a general-purpose recurring job scheduler is not implemented.

The current implementation focuses on reliable submission, delayed availability, retry scheduling, worker execution, and recovery rather than providing a full recurring scheduling platform.

## 11. Reliability Guarantees and Limitations

### 11.1 Implemented Guarantees

QueuePilot currently provides:

- Durable job persistence in PostgreSQL.
- Atomic job claiming using `FOR UPDATE SKIP LOCKED`.
- Transactional outbox publishing.
- Redis Streams consumer-group-based work distribution.
- Worker heartbeats and lease renewal.
- Recovery of jobs with expired execution leases.
- Claim-token validation to protect database state from stale workers.
- Retry scheduling with exponential backoff.
- Terminal `DEAD` state when retry attempts are exhausted or failures are non-retryable.
- Idempotent job submission using client-provided keys.
- Redis pending-message recovery using `XCLAIM`.
- Graceful worker shutdown with in-flight job draining.
- Integration and concurrency tests covering important reliability paths.
- Live Docker worker-crash recovery validation.

### 11.2 Known Limitations

The current implementation does not provide:

- Exactly-once execution of external side effects.
- Guaranteed termination of an old worker's external operation after lease expiration.
- Per-job handler-level timeout enforcement using the submitted `timeoutSeconds` value.
- Retry jitter.
- A general-purpose recurring job scheduler.
- A general-purpose PostgreSQL-to-Redis reconciliation service.
- A separate Redis dead-letter stream.
- Public API workflows for job cancellation or manual retry.
- Production-grade account and API-key provisioning workflows.

The system should therefore be understood as a fault-tolerant, at-least-once distributed job processing platform with database-backed coordination and recovery, rather than an exactly-once execution system.