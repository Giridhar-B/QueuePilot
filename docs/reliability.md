# QueuePilot – Reliability Architecture

## 1. Overview

QueuePilot is designed to process background jobs reliably across multiple worker instances and recover from certain infrastructure and execution failures.

The reliability model is built around:

- PostgreSQL as the durable source of truth.
- Redis Streams for asynchronous message transport.
- Transactional outbox publishing.
- Database-backed job claiming.
- Persisted execution attempts.
- Exponential retry backoff.
- Redis pending-message recovery.
- Lease-based recovery of abandoned executions.

The current implementation provides durable job state and recoverable execution. It does not guarantee exactly-once execution of external side effects.

## 2. Job Lifecycle

QueuePilot persists job state in PostgreSQL.

The supported job states are:

| State | Description |
|---|---|
| QUEUED | Job is waiting to be claimed for execution. |
| RUNNING | A worker has claimed the job. |
| RETRY_WAIT | A failed execution is waiting for its next eligible attempt. |
| SUCCEEDED | Job completed successfully. |
| FAILED | Job reached a terminal failure. |
| CANCELLED | Terminal cancellation state represented in the database schema. |

The normal processing lifecycle is:

1. A job is submitted and persisted as QUEUED.
2. A worker claims an eligible job.
3. The job enters RUNNING and an execution-attempt record is created.
4. The execution either succeeds or fails.
5. A retryable failure with attempts remaining can move the job into RETRY_WAIT.
6. A subsequent eligible attempt can be claimed and executed.
7. A successful execution moves the job to SUCCEEDED.
8. A terminal failure moves the job to FAILED.

The database schema includes CANCELLED as a job state. However, a public cancellation API and complete cancellation workflow are not currently implemented.

## 3. Retry Mechanism

QueuePilot supports retry handling for failed job executions.

The retry mechanism considers:

- The job's maximum attempt count.
- The current execution-attempt number.
- Whether the failure is retryable.
- Whether the failure is explicitly non-retryable.

A failure represented by `NonRetryableJobException` is not retried.

### Exponential backoff

The current retry policy uses:

- Initial delay: 5 seconds.
- Maximum delay: 300 seconds.
- Exponential multiplier: 2.
- Maximum delay cap: 5 minutes.

The retry delay follows:

```text
delay = min(5 × 2^(attemptNumber - 1), 300) seconds
```

Examples:

| Failed attempt | Retry delay |
|---|---:|
| 1 | 5 seconds |
| 2 | 10 seconds |
| 3 | 20 seconds |
| 4 | 40 seconds |
| 5 | 80 seconds |
| 6 | 160 seconds |
| 7 and later | 300 seconds |

Jitter is not currently added to retry delays.

When another attempt is permitted:

1. The failed attempt is recorded.
2. The job is moved into the retry-wait lifecycle.
3. The next eligible execution time is calculated.
4. A `JOB_RETRY_SCHEDULED` outbox event is persisted with that availability time.
5. The outbox dispatcher publishes the event when it becomes eligible.
6. A worker can subsequently claim the job.

If the failure is non-retryable or the maximum attempt count has been exhausted, the job becomes FAILED.

Manual retry of terminal jobs through a public API is not currently implemented.

## 4. Worker Failure Recovery

A worker may terminate unexpectedly while processing a job because of:

- Application crashes.
- Container termination.
- Machine shutdown.
- Process interruption.
- Infrastructure or connectivity failures.

QueuePilot uses database-backed execution leases to identify potentially abandoned jobs.

When a job is claimed, the platform records:

- Job ID.
- Worker ID.
- Claim token.
- Claim timestamp.
- Lease expiration time.
- Execution-attempt information.

### Lease-based recovery

A recovery component periodically checks for expired job leases.

The recovery process identifies abandoned executions, updates their execution-attempt records, and makes eligible jobs available for another attempt according to the retry policy.

An expired lease is evidence that a worker's claim is no longer valid. It does not prove that the original process or an external operation has stopped.

### Verified crash-recovery behavior

The crash-recovery mechanism was tested using Docker Compose:

1. A worker claimed a job and began execution.
2. The worker container was terminated while the attempt was running.
3. The execution lease expired.
4. The abandoned attempt was recorded as TIMED_OUT.
5. Another worker claimed the job.
6. The subsequent attempt completed successfully.

The database showed the first attempt as TIMED_OUT, the second attempt as SUCCEEDED, and the final job status as SUCCEEDED.

This verifies recovery from a worker-container failure through the lease-based mechanism.

The current implementation should not be described as providing continuous worker heartbeats or periodic lease renewal unless those capabilities are added and verified.

## 5. Duplicate Message Handling

Redis Streams uses consumer groups and maintains pending-message information.

A message may remain pending when a worker consumes it but terminates before acknowledging it.

QueuePilot supports recovery of eligible pending messages:

1. Workers inspect pending messages in the consumer group.
2. Messages that have remained idle beyond the configured threshold can be reclaimed.
3. The recovering worker processes the message through the normal job-execution pipeline.
4. PostgreSQL determines whether the corresponding job is eligible for execution.
5. The Redis message is acknowledged when the job state permits it.

The database-backed claim operation is the primary coordination mechanism for preventing multiple workers from claiming the same eligible job concurrently.

A Redis message is a notification that a job may be ready for execution. It is not authoritative job state.

The consumer also considers the current database state before acknowledging a message. Messages are not acknowledged when the job remains QUEUED and is not yet safe to process or discard.

This approach supports at-least-once message handling. Duplicate message delivery is possible and must be expected.

## 6. Transactional Outbox Pattern

QueuePilot uses a transactional outbox to coordinate job persistence and message publication.

When a client submits a job:

1. The job record is inserted into PostgreSQL.
2. A corresponding outbox event is inserted into PostgreSQL.
3. Both operations occur within the same database transaction.

The outbox dispatcher periodically:

1. Claims eligible unpublished events.
2. Publishes each event to Redis Streams.
3. Marks successfully published events as published.
4. Records publication failures for subsequent handling.

Outbox records include publication and lease-related metadata to support dispatcher coordination and recovery.

### Failure scenarios

**Redis is unavailable**

The dispatcher cannot publish the event. The publication failure is recorded, and the unpublished event remains available for subsequent handling.

**Dispatcher terminates before publishing**

The event remains unpublished and can be considered by a subsequent dispatcher run.

**Dispatcher publishes but terminates before recording success**

The event may be published again when the unpublished record is processed again.

Duplicate publication is therefore possible. Workers must use PostgreSQL job state and database-backed claiming rather than assuming every Redis message represents a new execution.

The transactional outbox prevents the job-submission transaction from committing without also recording the event required to initiate processing.

It does not make PostgreSQL and Redis one atomic transaction.

## 7. Idempotency and Execution Safety

QueuePilot implements idempotency for job submission and coordination for job execution.

### Job submission idempotency

Clients can provide an optional `Idempotency-Key` header when submitting a job.

The key is unique within an account.

When a submission uses an existing key:

- An equivalent request returns the existing job.
- A different request using the same key returns an HTTP conflict response.
- The database enforces uniqueness for non-null idempotency keys within an account.

Request equivalence considers the job type, payload, priority, maximum attempts, timeout, and requested availability time when provided.

### Execution coordination

Database-backed job claiming coordinates concurrent workers.

Each claim creates a unique claim token and a corresponding execution-attempt record.

Execution-result persistence uses the job and claim token to identify the corresponding attempt.

This protects database result updates from being associated with an unrelated execution attempt. It does not guarantee that an old worker cannot complete an external operation after its lease expires.

### External side-effect limitations

Consider a webhook operation:

1. A worker sends an HTTP request.
2. The remote service successfully processes the request.
3. The worker terminates before recording success in PostgreSQL.
4. The job is recovered and executed again.

The external operation may therefore happen more than once.

QueuePilot does not guarantee exactly-once external side effects.

Handlers should use downstream idempotency keys where supported and implement appropriate duplicate handling.

## 8. Execution Timeouts and Leases

Job submissions can specify a `timeoutSeconds` value, which is validated and persisted with the job.

Execution leases are a separate mechanism used to detect abandoned worker claims.

The lease-recovery mechanism was verified through the worker crash-recovery test described earlier.

These mechanisms should not be confused with a complete handler-level timeout system.

In particular:

- An execution lease expiring does not prove that an external operation has stopped.
- Java thread interruption cannot guarantee termination of an external operation.
- A network request may require its own connection and response timeouts.
- External operations may complete even after the worker's lease has expired.

Handler-level timeout enforcement and cooperative cancellation should be treated as separate implementation requirements rather than assumed guarantees.

## 9. Database and Redis Responsibilities

QueuePilot deliberately separates durable job state from message transport.

| Responsibility | PostgreSQL | Redis Streams |
|---|---|---|
| Job records | Authoritative storage | No |
| Execution attempts | Authoritative storage | No |
| Job status | Authoritative storage | No |
| Outbox events | Authoritative storage | No |
| Message delivery | No | Yes |
| Consumer-group state | No | Yes |
| Pending-message tracking | No | Yes |
| Job execution coordination | Yes | No |

A Redis message does not determine whether a job has succeeded, failed, or is eligible for execution.

Workers consult PostgreSQL before executing jobs.

A general-purpose reconciliation service that compares all job records against Redis publication and processing activity is not currently implemented.

## 10. Scheduling Scope

The database schema contains scheduling-related structures, including schedule definitions and scheduled-occurrence constraints.

However, a general-purpose scheduler that:

- Finds due one-time schedules.
- Evaluates recurring schedules.
- Generates jobs for scheduled occurrences.
- Advances schedule execution times.
- Recovers missed schedule occurrences.

is not currently implemented.

The existence of schedule tables and database constraints should not be interpreted as a completed scheduling subsystem.

## 11. Reliability Guarantees and Limitations

### Implemented

- Durable job persistence in PostgreSQL.
- Transactional creation of jobs and outbox events.
- Asynchronous event publication through Redis Streams.
- Database-backed concurrent job claiming.
- Persisted execution-attempt history.
- Retryable and non-retryable failure handling.
- Exponential retry backoff with a five-minute cap.
- Redis pending-message recovery.
- Lease-based recovery of abandoned executions.
- Idempotent job submission using an optional account-scoped key.
- Docker Compose deployment with multiple worker instances.

### Not currently implemented or guaranteed

- Exactly-once execution of external side effects.
- General-purpose PostgreSQL-to-Redis queue reconciliation.
- Worker heartbeat and periodic lease renewal.
- Retry-delay jitter.
- Public job cancellation and manual retry APIs.
- General-purpose recurring and one-time schedule execution.
- Guaranteed termination of external operations when a lease expires.
- Full handler-level timeout enforcement for every task type.

QueuePilot prioritizes durable state, coordinated execution, retry handling, and recovery from worker failures. Its delivery model assumes duplicate messages and repeated execution attempts are possible.
