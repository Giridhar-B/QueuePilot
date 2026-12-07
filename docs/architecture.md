# QueuePilot – System Architecture

## 1. Project Overview

QueuePilot is a distributed background job processing platform built using Java 21, Spring Boot, PostgreSQL, and Redis Streams.

Client applications submit jobs through a REST API. The API persists each job in PostgreSQL and records an associated outbox event in the same database transaction. An outbox dispatcher publishes eligible events to Redis Streams, where independent background workers consume messages and execute the corresponding job handlers.

PostgreSQL is the durable source of truth. Redis Streams acts as the message transport layer.

### Implemented capabilities

- Asynchronous job submission and execution
- API-key authentication
- Durable job and execution-attempt records
- Transactional outbox pattern
- Redis Streams consumer groups
- Multiple worker instances
- Concurrent job claiming using PostgreSQL row locking
- Job prioritization
- Idempotent job submission using an optional idempotency key
- Retry handling with exponential backoff
- Lease-based recovery of abandoned executions
- Execution history and persisted job results

### Current scope

The current implementation focuses on the backend job-processing pipeline. It does not include a completed frontend dashboard, general-purpose recurring-job scheduler, or public APIs for job cancellation, manual retry, and job-status queries.

## 2. Technology Stack

| Component | Technology |
|---|---|
| Language | Java 21 |
| Backend Framework | Spring Boot 4.1.2 |
| Build Tool | Maven |
| Database | PostgreSQL 17 |
| Database Migrations | Flyway |
| Message Transport | Redis Streams |
| ORM | Spring Data JPA / Hibernate |
| Security | Spring Security, API-key authentication |
| Validation | Jakarta Bean Validation |
| Testing | JUnit, Mockito, Spring Boot Test |
| Containerization | Docker, Docker Compose |

The frontend and API documentation tooling are not part of the current implementation.

## 3. System Components

### 3.1 REST API

The REST API accepts job submissions from authenticated clients.

Implemented endpoint:

- `POST /api/v1/jobs` – submits a new job.

Responsibilities:

- Validate incoming job-submission requests.
- Authenticate clients using API keys.
- Apply job priority and execution-limit defaults.
- Support optional idempotency keys.
- Persist the job and its outbox event.
- Return an HTTP `202 Accepted` response.

The API currently focuses on job submission. Job retrieval, listing, cancellation, and manual retry endpoints are not implemented.

### 3.2 API-Key Authentication

QueuePilot uses API keys to authenticate clients.

- Raw API keys are hashed using SHA-256 before database lookup.
- The database stores the key hash rather than the raw key.
- Revoked and expired keys are rejected.
- Authenticated requests are associated with an account.

Account and API-key provisioning currently requires database-level setup. A public provisioning endpoint is not implemented.

### 3.3 PostgreSQL

PostgreSQL is the primary source of truth for the platform.

It stores:

- Accounts and API-key records
- Job definitions and payloads
- Job execution attempts
- Outbox events
- Scheduling-related schema

Job records contain execution state, priority, attempt count, availability time, worker claim information, lease information, and execution results or errors.

The database also enforces constraints and indexes that support job claiming, idempotency, and lease recovery.

Although scheduling-related tables exist in the schema, a general-purpose schedule execution service is not currently implemented.

### 3.4 Redis Streams

Redis Streams provides asynchronous message transport between the outbox dispatcher and background workers.

Responsibilities:

- Store published job events.
- Distribute messages through consumer groups.
- Track pending messages.
- Support message acknowledgement.
- Allow workers to recover eligible pending messages.

Redis is not the durable source of truth for job state. Job execution state remains in PostgreSQL.

### 3.5 Transactional Outbox Dispatcher

The transactional outbox pattern prevents a job from being persisted without also recording the event required to initiate processing.

When a job is submitted:

1. The job is saved in PostgreSQL.
2. A corresponding outbox event is saved in the same database transaction.
3. The dispatcher claims eligible unpublished events.
4. The dispatcher publishes each event to Redis Streams.
5. Successfully published events are marked as published.
6. Publication failures are recorded for subsequent handling.

The dispatcher runs periodically and publishes events independently of the original API request.

### 3.6 Background Workers

Workers consume job events from the Redis Streams consumer group.

Responsibilities:

- Recover eligible pending messages.
- Consume newly published messages.
- Identify the corresponding job in PostgreSQL.
- Claim eligible jobs before execution.
- Invoke the appropriate job handler.
- Persist execution results and attempt history.
- Acknowledge messages when the job state permits it.

The API and worker roles use the same Spring Boot application, with configuration determining which role is active.

Multiple worker containers can run concurrently using Docker Compose.

### 3.7 Job Claiming and Concurrency Control

Workers must claim jobs before executing them to prevent multiple workers from claiming the same eligible job concurrently.

QueuePilot uses PostgreSQL row-level locking with `FOR UPDATE SKIP LOCKED` when selecting eligible jobs.

When a job is claimed:

- A worker ID is recorded.
- A unique claim token is generated.
- A lease expiration time is assigned.
- A new execution-attempt record is created.

This allows multiple workers to claim different eligible jobs without waiting on rows already locked by other workers.

### 3.8 Job Execution and Task Handlers

The worker execution pipeline delegates processing to handlers through a common handler contract.

The currently implemented handlers are:

| Handler | Current behavior |
|---|---|
| EMAIL | Validates recipient, subject, and body fields. Does not send an actual email. |
| PDF | Validates PDF-related input, including content and filename. Does not generate a PDF file. |
| WEBHOOK | Executes HTTP requests and classifies responses into successful, retryable, or non-retryable outcomes. |

The WEBHOOK handler supports GET, POST, PUT, PATCH, and DELETE requests.

Image processing is not currently implemented.

### 3.9 Retry and Failure Handling

Failed executions are recorded in PostgreSQL.

The retry mechanism:

- Distinguishes retryable failures from non-retryable failures.
- Checks the configured maximum attempt count.
- Calculates retry delays using exponential backoff.
- Caps the retry delay at five minutes.
- Records a retry-scheduled outbox event when another attempt is permitted.

The initial retry delay is five seconds.

Each execution attempt is persisted separately, allowing the platform to retain execution history.

### 3.10 Lease-Based Recovery

A worker may stop unexpectedly while processing a job. QueuePilot uses database-backed leases to detect abandoned executions.

The lease recovery component periodically checks for expired job leases and recovers eligible abandoned executions.

A recovered job can become eligible for another attempt and be processed by a surviving worker.

This mechanism was verified in a Docker Compose crash-recovery test: a worker container was terminated during an execution, the lease expired, and another worker successfully completed the subsequent attempt.

This is lease-based execution recovery, not a general-purpose PostgreSQL-to-Redis reconciliation service.

## 4. High-Level Job Processing Flow

1. A client submits a job through `POST /api/v1/jobs`.
2. The API authenticates the API key and validates the request.
3. The job and its outbox event are persisted in one PostgreSQL transaction.
4. The outbox dispatcher publishes the event to Redis Streams.
5. A worker consumes the event from the consumer group.
6. The worker claims the corresponding job in PostgreSQL.
7. The worker executes the appropriate handler.
8. The execution result and attempt history are persisted in PostgreSQL.
9. The worker acknowledges the Redis message when the job state permits it.

## 5. Reliability and Delivery Guarantees

QueuePilot uses several mechanisms to improve reliability:

- **Durable state:** PostgreSQL stores job and execution state.
- **Transactional outbox:** Job persistence and event creation happen in the same database transaction.
- **Concurrent claiming:** PostgreSQL row locking prevents competing workers from claiming the same eligible job simultaneously.
- **Consumer groups:** Redis Streams distributes messages across worker instances.
- **Pending-message recovery:** Workers can recover eligible messages left pending by interrupted consumers.
- **Execution leases:** Expired leases allow abandoned jobs to be recovered.
- **Retry handling:** Retryable failures can be rescheduled using exponential backoff.
- **Submission idempotency:** An optional idempotency key prevents equivalent submissions from creating duplicate jobs for the same account.

The system follows an at-least-once processing model. Duplicate message delivery and repeated execution attempts are possible. The platform does not guarantee exactly-once execution of external side effects; handlers that perform external operations should implement appropriate idempotency protections.

## 6. Deployment Architecture

The current deployment uses Docker Compose to run:

- One Spring Boot API container
- Multiple Spring Boot worker containers
- PostgreSQL
- Redis

The API and workers use the same backend image but run with different configuration.

The worker service can be scaled independently. For example:

```bash
docker compose up -d --build --scale worker=3
```

PostgreSQL and Redis run as separate infrastructure services with persistent Docker volumes.

The backend follows a modular monolith architecture: API handling, job submission, outbox publishing, worker consumption, execution, and recovery are separate logical components within one Spring Boot application.

## 7. Planned Extensions

The following capabilities are potential future extensions and should not be considered implemented features:

- React-based monitoring dashboard
- Job retrieval and listing APIs
- Job cancellation and manual retry APIs
- One-time and recurring schedule execution
- General-purpose reconciliation between PostgreSQL and Redis
- Actual email delivery and PDF generation
- Image-processing handlers
- OpenAPI / Swagger API documentation
- Production account and API-key provisioning endpoints

These extensions can build on the existing job-submission, dispatching, and worker-execution pipeline.