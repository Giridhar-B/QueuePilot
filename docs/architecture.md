# QueuePilot – System Architecture

## 1. Project Overview

QueuePilot is a backend distributed job processing platform built with Java 21, Spring Boot, PostgreSQL, and Redis Streams.

It provides an API for submitting jobs and a worker system for processing them asynchronously. PostgreSQL acts as the source of truth for job state, while Redis Streams provides message delivery between the transactional outbox publisher and worker containers.

The system is designed to handle concurrent job processing, worker failures, retries, and recovery without relying on Redis as the authoritative record of job execution.

### Current Scope

The current implementation focuses on the backend job-processing pipeline.

It includes:

- API-key-authenticated job submission and retrieval.
- PostgreSQL-backed job persistence and execution state.
- Transactional outbox publishing through Redis Streams.
- Concurrent job claiming across worker containers.
- Retry scheduling and terminal failure handling.
- Worker heartbeats, execution leases, and expired-lease recovery.
- Redis pending-message recovery.
- Application metrics and Actuator endpoints.

The project does not include a completed frontend dashboard, general-purpose recurring-job scheduler, public API-key provisioning workflow, or public APIs for job cancellation and manual retry.

## 2. High-Level Architecture

```mermaid
flowchart TD
    Client[API Client]
    API[Spring Boot API<br/>API-Key Authentication]

    subgraph PG[PostgreSQL - Source of Truth]
        Jobs[(Jobs, Attempts, Leases)]
        Outbox[(Transactional Outbox)]
        Keys[(Accounts and API Keys)]
    end

    Publisher[Outbox Publisher]
    Redis[(Redis Streams<br/>Consumer Groups)]
    Workers[Worker Containers]
    Handler[Job Handlers]
    Recovery[Lease Recovery]

    Client -->|REST API| API
    API -->|Validate API key| Keys
    API -->|Save job and outbox event<br/>in one transaction| PG

    Outbox -->|Poll unpublished events| Publisher
    Publisher -->|Publish events| Redis

    Redis -->|Deliver messages| Workers
    Workers -->|Claim eligible jobs<br/>FOR UPDATE SKIP LOCKED| Jobs
    Workers --> Handler

    Workers -->|Persist results and attempts| Jobs
    Workers -->|Heartbeat and lease renewal| Jobs
    Workers -->|Acknowledge messages| Redis

    Recovery -->|Detect expired leases<br/>and recover jobs| Jobs
    Recovery -->|Create retry events| Outbox
```

### Component Responsibilities

| Component | Responsibility |
|---|---|
| API | Authenticates requests, applies rate limits, and accepts job submissions and queries. |
| PostgreSQL | Stores jobs, attempts, leases, API keys, and transactional outbox events. |
| Outbox Publisher | Publishes committed job events to Redis Streams. |
| Redis Streams | Delivers job notifications to worker containers using consumer groups and tracks pending messages. |
| Worker Containers | Claim eligible jobs, execute handlers, renew leases, and persist execution results. |
| Job Handlers | Execute the operation associated with a job type. |
| Lease Recovery | Detects expired execution leases and makes eligible jobs available for another attempt. |
| Micrometer | Records job-submission counters, execution counters, and execution-duration metrics. |

The API and worker roles use the same Spring Boot application but run in separate configurations. This keeps the implementation modular while allowing the API and workers to be deployed as separate containers.

The architecture is a modular backend application with independently running API and worker roles, rather than a collection of separately deployed microservices.

## 3. API Layer

The API layer exposes REST endpoints for job submission and job retrieval.

### 3.1 Job Endpoints

| Method | Endpoint | Description |
|---|---|---|
| POST | `/api/v1/jobs` | Submit a new job. |
| GET | `/api/v1/jobs/{jobId}` | Retrieve a job by its ID. |
| GET | `/api/v1/jobs` | Retrieve a paginated list of jobs, with optional status filtering. |

The job-list endpoint supports:

- `page`: Page number, default `0`.
- `size`: Page size, default `20`, maximum `100`.
- `status`: Optional job-status filter.

Results are ordered by creation time in descending order and scoped to the authenticated account.

Job submission supports fields such as:

- Job type.
- Payload.
- Priority.
- Maximum attempts.
- Timeout configuration.
- Optional availability timestamp.
- Idempotency key through the `Idempotency-Key` header.

The API supports job submission, retrieval by ID, and paginated job listing with optional status filtering. Job cancellation and manual retry endpoints are not implemented.

### 3.2 API-Key Authentication

QueuePilot uses API-key-based authentication.

Clients provide their API key through the `X-API-Key` request header.

The authentication flow:

1. Extracts the API key from the request header.
2. Computes its SHA-256 hash.
3. Looks up the corresponding stored key record.
4. Rejects missing or invalid keys.
5. Rejects revoked keys.
6. Rejects keys whose expiration time has been reached.
7. Establishes the authenticated account context.
8. Allows authorized requests to proceed.

Only the API-key hash is stored in PostgreSQL. The raw key is provided to the client when it is generated and cannot be recovered from the stored hash.

API-key expiration and revocation are checked during authentication.

API keys are provisioned manually in the database. A public API-key creation or account-management endpoint is not implemented.

### 3.3 API-Key Rate Limiting

QueuePilot implements Redis-backed per-API-key rate limiting.

The rate limiter uses Redis atomic operations to track request counts for each API key within a configured time window.

- Requests are grouped by API-key hash.
- Redis `INCR` tracks request counts.
- `PEXPIRE` establishes the expiration window.
- The default configuration allows 100 requests per API key per minute.

Redis provides the shared counter state, allowing rate limits to be applied across API instances rather than independently within each application process.

When the configured limit is exceeded, the API returns HTTP `429 Too Many Requests` with a `Retry-After` header.

### 3.4 API Error Handling

Relevant authentication and rate-limiting responses include:

| HTTP status | Meaning |
|---|---|
| `401 Unauthorized` | Missing, invalid, expired, or revoked API key. |
| `429 Too Many Requests` | API-key rate limit exceeded. |
| `503 Service Unavailable` | API-key validation cannot be completed because of a database failure. |

## 4. PostgreSQL – Source of Truth

PostgreSQL is the authoritative storage layer for job execution state.

It stores:

- Job definitions and payloads.
- Job status and scheduling information.
- Attempt history.
- Worker lease information.
- Account and API-key records.
- Transactional outbox events.

Redis is not treated as the source of truth for whether a job has completed or whether it is eligible for execution.

### 4.1 Job Claiming

Workers claim eligible jobs using PostgreSQL row-level locking with:

```sql
FOR UPDATE SKIP LOCKED
```

This allows multiple workers to attempt job claiming concurrently without waiting on rows already locked by another transaction.

A worker claims an eligible job, updates its execution state, and establishes the corresponding lease information.

The database transaction ensures that competing workers cannot simultaneously claim the same eligible job.

### 4.2 Job Attempts

Job execution attempts are recorded in PostgreSQL.

Attempt records provide information about individual executions, including their status, timing, and error details.

This allows the system to distinguish the overall job state from the history of its execution attempts.

### 4.3 Job Leases

A lease represents the period during which a worker is considered responsible for processing a claimed job.

Lease information is stored in PostgreSQL and is used to detect jobs whose workers have stopped making progress.

Workers periodically renew their leases through heartbeats while processing jobs.

If a worker fails and its lease expires, the recovery mechanism can identify the job for recovery.

Claim tokens are used to protect database updates from stale workers. A worker with an outdated claim token cannot successfully update the job using that stale claim.

Claim-token protection applies to database state transitions. It does not guarantee that an external operation already started by a stale worker is automatically cancelled.

### 4.4 Job Lifecycle

The application uses the following job states:

| Status | Description |
|---|---|
| `QUEUED` | Job has been accepted and is waiting to be claimed. |
| `RUNNING` | A worker has claimed the job and is executing it. |
| `RETRY_WAIT` | A failed execution is waiting for its next eligible retry time. |
| `SUCCEEDED` | Job execution completed successfully. |
| `DEAD` | Job reached a terminal failure state. |
| `CANCELLED` | Job is in the terminal cancelled state. |

A job transitions to `DEAD` when its maximum attempts are exhausted or when a failure is classified as non-retryable.

The `DEAD` status is the application's terminal dead-letter state. A separate Redis dead-letter stream is not implemented.

## 5. Transactional Outbox Pattern

QueuePilot uses the transactional outbox pattern to coordinate PostgreSQL job submission with Redis message publication.

When a client submits a job, the API creates the job record and its corresponding outbox event in the same PostgreSQL transaction.

This ensures that the job and the event required to publish it are committed together.

### 5.1 Outbox Publishing Flow

1. The API receives a job submission request.
2. The job record is inserted into PostgreSQL.
3. A corresponding outbox event is inserted in the same transaction.
4. The outbox publisher polls for unpublished events.
5. The publisher claims eligible events using database lease information.
6. The publisher sends the events to Redis Streams.
7. Successfully published events are marked as published.

### 5.2 Failure Handling

The outbox prevents a job from being committed without its corresponding publication event.

However, duplicate Redis messages are possible.

For example, if the publisher successfully publishes an event but crashes before marking it as published, the event may be published again after recovery.

This is expected behavior for the outbox implementation. Workers rely on PostgreSQL job state and claiming rules rather than treating every Redis message as an independent job execution.

The outbox provides durable publication intent, but it does not provide exactly-once message delivery.

## 6. Redis Streams – Message Delivery

Redis Streams provides asynchronous message delivery between the outbox publisher and worker containers.

QueuePilot uses Redis consumer groups so multiple workers can participate in processing messages from the same stream.

Redis is responsible for message delivery and pending-message tracking. PostgreSQL remains authoritative for job eligibility and execution state.

### 6.1 Consumer Groups

Workers consume messages through a Redis consumer group.

The consumer group maintains delivery information and tracks messages that have been delivered but not acknowledged.

After processing a message through the normal execution flow, the worker acknowledges it.

### 6.2 Pending Message Recovery

If a worker receives a Redis message but fails before acknowledging it, the message may remain pending in the consumer group.

QueuePilot uses Redis `XCLAIM` to reclaim eligible idle pending messages.

The reclaimed message is passed through the normal processing pipeline, where PostgreSQL determines whether the associated job is still eligible for execution.

This prevents Redis pending-message state from independently determining whether a job should run.

Pending-message recovery and PostgreSQL lease recovery are separate mechanisms. One recovers unacknowledged Redis messages; the other recovers jobs whose execution leases have expired.

## 7. Worker Processing

Workers are responsible for executing jobs asynchronously.

Each worker:

1. Polls Redis Streams for available messages.
2. Uses PostgreSQL to claim an eligible job.
3. Executes the corresponding job handler.
4. Records execution results and attempt information.
5. Renews its lease while processing.
6. Acknowledges the Redis message after processing.

Each worker's polling loop processes its fetched batch sequentially. Multiple worker containers provide concurrency across containers.

The API and worker roles run in separate application configurations. Worker-side scheduled tasks support stream polling, heartbeat activity, and recovery-related processing.

### 7.1 Job Handlers

QueuePilot currently supports the following handler types:

| Handler | Current behavior |
|---|---|
| WEBHOOK | Performs real HTTP requests to configured destinations. |
| EMAIL | Validates the email job payload; does not send email. |
| PDF | Validates the PDF job payload; does not generate PDF files. |

The webhook handler supports GET, POST, PUT, PATCH, and DELETE requests.

Handlers are separated from the core job-processing flow so that the execution logic can be extended without coupling each job type to the worker infrastructure.

### 7.2 Handler Timeout

The job model includes a `timeoutSeconds` field.

However, the webhook handler currently uses a fixed 15-second HTTP request timeout. Per-job timeout enforcement at the handler level is not implemented.

The presence of the timeout field does not imply that the configured value is enforced for every handler.

## 8. Retry Mechanism

QueuePilot supports retry scheduling for failed job executions.

When an execution fails and the failure is eligible for retry, the system schedules another attempt instead of immediately executing the job again.

### 8.1 Exponential Backoff

The configured retry delay follows exponential backoff:

```text
delay = min(5 × 2^(attemptNumber - 1), 300) seconds
```

The configuration uses:

- Initial delay: 5 seconds.
- Backoff multiplier: 2.
- Maximum delay: 300 seconds.
- Retry jitter: Not implemented.

The initial retry delays are:

| Retry attempt | Delay |
|---|---:|
| 1 | 5 seconds |
| 2 | 10 seconds |
| 3 | 20 seconds |
| 4 | 40 seconds |
| Subsequent retries | Doubles up to 300 seconds |

`NonRetryableJobException` is used for failures that should bypass the normal retry path.

### 8.2 Retry Scheduling Flow

1. A worker records the failed attempt.
2. The system determines whether the failure is eligible for retry.
3. If retry is allowed and attempts remain, the job transitions to `RETRY_WAIT` and receives a future availability time.
4. A `JOB_RETRY_SCHEDULED` event is written to the transactional outbox.
5. The outbox publisher publishes the event to Redis Streams.
6. A worker receives the notification and attempts to claim the job when it becomes eligible.
7. If the failure is non-retryable or the maximum number of attempts has been reached, the job transitions to `DEAD`.

PostgreSQL determines when a job is eligible for another attempt. Redis provides the notification and delivery mechanism.

## 9. Lease Recovery

Lease recovery handles jobs whose workers fail while processing them.

A worker may stop unexpectedly because of a container crash, process termination, or infrastructure failure.

In these cases, its lease eventually expires.

The lease recovery process checks for expired leases and identifies jobs that can be recovered.

### 9.1 Recovery Flow

1. A worker claims a job and establishes a lease.
2. The worker periodically renews the lease.
3. The worker stops unexpectedly.
4. Heartbeats stop and the lease expires.
5. The recovery process detects the expired lease.
6. The job is made eligible for another execution attempt according to the recovery and retry rules.
7. If another attempt is permitted, a retry event is written to the transactional outbox.
8. The outbox publisher sends the event to Redis Streams.
9. A replacement worker receives the message and attempts to claim the job.

If the maximum number of attempts has been exhausted, the job transitions to `DEAD` instead of being scheduled for another attempt.

### 9.2 Two Separate Recovery Mechanisms

QueuePilot has two related but distinct recovery mechanisms:

| Mechanism | What it recovers | Main mechanism |
|---|---|---|
| PostgreSQL lease recovery | Jobs whose workers stopped renewing their execution leases. | Lease expiration and recovery processing. |
| Redis pending-message recovery | Messages delivered to workers but left unacknowledged. | Redis `XCLAIM`. |

These mechanisms address different failure scenarios. PostgreSQL determines job execution eligibility, while Redis tracks message delivery.

### 9.3 Live Worker-Crash Validation

The recovery flow was validated using Docker Compose:

1. A webhook job was submitted and entered the `RUNNING` state.
2. The active worker container was terminated while processing the job.
3. The job remained recorded in PostgreSQL with its original attempt information.
4. A replacement worker was started.
5. The recovery process detected the expired lease.
6. The job was scheduled for another attempt and delivered through the outbox and Redis Streams.
7. The replacement worker processed the job successfully.

The observed recovery log was:

```text
Recovered 1 expired job lease(s)
```

The job completed successfully on its second attempt.

**External side-effect limitation:** The original webhook request may already have reached its destination before the worker was terminated. Consequently, the retry could cause the external operation to happen more than once. The demonstration validates job recovery, not exactly-once webhook delivery.

The demonstration verified that a worker failure does not require the job to be resubmitted by the API client.

See [Live Docker Worker-Crash Recovery](live-crash-recovery.md) for the complete demonstration.

## 10. Graceful Shutdown

QueuePilot supports graceful worker shutdown.

During shutdown, workers stop accepting new work and allow in-flight processing to drain according to the configured shutdown behavior.

Heartbeats continue while active jobs are draining so that valid executions do not lose their leases prematurely.

This reduces the likelihood of terminating active job execution unnecessarily during normal container or application shutdown.

Graceful shutdown complements lease-based recovery, which handles unexpected worker termination.

## 11. Observability and Health Checks

QueuePilot exposes Spring Boot Actuator endpoints and custom Micrometer metrics.

### 11.1 Actuator Endpoints

| Endpoint | Access | Purpose |
|---|---|---|
| `/actuator/health` | Public | Reports application health. |
| `/actuator/info` | API key required | Exposes application information. |
| `/actuator/metrics` | API key required | Exposes application metrics. |

The health endpoint is publicly accessible. The information and metrics endpoints are protected by API-key authentication.

### 11.2 Custom Metrics

QueuePilot records the following custom Micrometer metrics:

| Metric | Type | Description |
|---|---|---|
| `queuepilot.jobs.submitted` | Counter | Number of jobs submitted. |
| `queuepilot.jobs.executions` | Counter | Number of recorded job execution outcomes. |
| `queuepilot.jobs.execution.duration` | Timer | Duration of recorded job executions. |

Execution metrics include outcome tags to distinguish successful and unsuccessful executions.

The metrics are integrated into the job-submission and execution services.

Prometheus/Grafana dashboards and a dedicated monitoring UI are not currently included.

## 12. Deployment Architecture

QueuePilot uses Docker Compose to run its application infrastructure locally.

The main services include:

- API application.
- PostgreSQL.
- Redis.
- Worker containers.

The API and workers use the same application image but run in separate roles.

Multiple worker containers can be started to demonstrate concurrent processing and worker recovery.

For example:

```bash
docker compose up -d --scale worker=3
```

This starts three worker containers, allowing jobs to be processed concurrently across workers.

The application can also be tested with a single worker to compare execution behavior.

## 13. Reliability Guarantees and Limitations

### Implemented

- PostgreSQL-backed job persistence.
- Transactional job submission and outbox event creation.
- Asynchronous message delivery through Redis Streams.
- Consumer groups and pending-message recovery using `XCLAIM`.
- Concurrent job claiming using `FOR UPDATE SKIP LOCKED`.
- Worker heartbeats and lease renewal.
- Expired lease detection and recovery.
- Retry scheduling with exponential backoff.
- Retryable and non-retryable failure handling.
- Terminal `DEAD` status for exhausted or non-retryable jobs.
- Claim-token protection against stale database updates.
- Idempotent job submission using account-scoped idempotency keys.
- API-key expiration and revocation validation.
- Redis-backed per-API-key rate limiting.
- Graceful worker shutdown.
- Spring Boot Actuator health, information, and metrics endpoints.
- Custom Micrometer job metrics.
- Integration and concurrency testing.
- Live Docker worker-crash recovery validation.

### Guarantees and Limitations

**At-least-once processing**

A job may be attempted more than once due to retries, worker failures, or message redelivery. The system does not guarantee exactly-once execution of external side effects.

**External operation limitations**

Claim-token protection prevents stale workers from successfully updating protected database state. It cannot guarantee that an old worker stops an external HTTP operation after its lease expires.

**Outbox publication**

An event may be published more than once if the publisher crashes after publishing but before marking the event as published.

**Timeout enforcement**

The webhook handler currently uses a fixed 15-second HTTP timeout. The job's configured timeout is not enforced individually by the handler.

**Scheduling**

The job model contains availability and scheduling-related fields, but a general-purpose recurring-job scheduler is not implemented.

**Reconciliation**

A general-purpose reconciliation service that continuously compares PostgreSQL job state with Redis Streams state is not implemented. Recovery relies on the implemented outbox, pending-message, and lease-recovery mechanisms.

**Retry policy**

Retry jitter is not implemented.

**Dead-letter handling**

The application uses the terminal PostgreSQL `DEAD` job status. A separate Redis dead-letter stream is not implemented.

**API management**

Public APIs for job cancellation, manual retry, and API-key provisioning are not implemented.

**Monitoring**

Custom Micrometer metrics are implemented, but Prometheus/Grafana dashboards and a dedicated monitoring UI are not included.

## 14. Design Goals

QueuePilot focuses on demonstrating practical backend and distributed-systems engineering concepts:

- Reliable asynchronous job submission.
- Transactional consistency between PostgreSQL and Redis publication.
- Safe concurrent job claiming.
- Worker failure detection and recovery.
- Retry scheduling and backoff.
- Message delivery and pending-message recovery.
- Lease-based execution ownership.
- Containerized multi-worker execution.
- Application-level metrics and observability.
- Integration and concurrency testing.

The architecture deliberately keeps PostgreSQL as the source of truth and uses Redis Streams as the asynchronous delivery layer. This separation makes job state and recovery decisions explicit, even when messages are duplicated or workers fail.