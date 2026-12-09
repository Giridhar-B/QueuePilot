# QueuePilot

[![QueuePilot CI](https://github.com/Giridhar-B/QueuePilot/actions/workflows/ci.yml/badge.svg)](https://github.com/Giridhar-B/QueuePilot/actions/workflows/ci.yml)

A distributed job processing platform built with **Java 21, Spring Boot, PostgreSQL, and Redis Streams**, focused on reliable job submission, concurrent execution, retry handling, and worker recovery.

PostgreSQL acts as the durable source of truth, while Redis Streams provides message transport between the transactional outbox publisher and distributed workers.

## Architecture

```mermaid
flowchart TD
    Client[API Client]
    API[Spring Boot API]

    subgraph PG[PostgreSQL]
        Jobs[(Jobs, attempts, leases)]
        Outbox[(Outbox events)]
    end

    Publisher[Outbox Publisher]
    Redis[(Redis Streams)]
    Workers[Worker Containers]
    Handler[Job Handlers]
    Recovery[Lease Recovery Scheduler]

    Client -->|REST API| API
    API -->|Save job and event in one transaction| PG
    Outbox -->|Poll unpublished events| Publisher
    Publisher -->|Publish events| Redis
    Redis -->|Consumer group| Workers
    Workers -->|Claim jobs using SKIP LOCKED| Jobs
    Workers --> Handler
    Workers -->|Persist results, attempts and heartbeats| Jobs
    Recovery -->|Recover expired leases and schedule retries| PG
```

### Job processing flow

1. A client submits a job through the REST API using an API key.
2. The API validates the request and persists the job in PostgreSQL.
3. A corresponding outbox event is saved in the same database transaction.
4. The outbox publisher publishes eligible events to Redis Streams.
5. Worker containers consume messages through a Redis consumer group.
6. Workers claim jobs using PostgreSQL row-level locking with `FOR UPDATE SKIP LOCKED`.
7. Jobs are dispatched to their registered handlers.
8. Execution results and attempt information are persisted in PostgreSQL.
9. Retryable failures can be rescheduled through delayed outbox events.
10. Worker heartbeats and lease renewal maintain active execution leases.
11. The lease recovery service identifies expired execution leases and recovers abandoned jobs.

## Tech stack

| Component | Technology |
|---|---|
| Language | Java 21 |
| Backend | Spring Boot 4.1.2 |
| Build | Maven |
| Database | PostgreSQL 17 |
| Message transport | Redis Streams |
| Persistence | Spring Data JPA / Hibernate |
| Database migrations | Flyway |
| Authentication | API keys with SHA-256 hashing |
| Rate limiting | Redis |
| Metrics | Micrometer and Spring Boot Actuator |
| Containerization | Docker and Docker Compose |
| Testing | JUnit 5, Spring Boot Test, MockMvc, Testcontainers |
| CI | GitHub Actions |

## Implemented features

### Job management

- REST API for job submission.
- Retrieve individual jobs by ID.
- Paginated job listing and status filtering.
- Request validation and payload-size limits.
- Account-scoped job submission and retrieval.
- Idempotent job submission using the `Idempotency-Key` header.
- API-key authentication using the `X-API-Key` header.
- SHA-256 API-key hashing.
- API-key expiration and revocation validation.
- Redis-backed API-key rate limiting.

### Distributed processing

- Transactional outbox pattern.
- Redis Streams publishing and consumer groups.
- Multiple worker containers.
- PostgreSQL-based concurrent job claiming using `FOR UPDATE SKIP LOCKED`.
- Persistent job-attempt tracking.
- Claim tokens to protect job state from outdated execution attempts.
- Worker heartbeats and execution lease renewal.
- Graceful worker shutdown.
- Pending-message recovery using Redis consumer-group mechanisms.

### Reliability

- Retry scheduling with exponential backoff.
- Configurable maximum execution attempts.
- Retryable and non-retryable failure handling.
- Worker lease expiration and recovery.
- Terminal `DEAD` job status when attempts are exhausted or a failure is non-retryable.
- Idempotent handling of duplicate job submissions.
- Transactional event publishing.
- At-least-once processing semantics.

### Observability

- Spring Boot Actuator health endpoints.
- Application information endpoint.
- Protected metrics endpoint.
- Custom job-submission and execution counters.
- Job execution duration metrics.
- Execution outcome tags for distinguishing successful and unsuccessful executions.

## Handler behavior

| Handler | Current behavior |
|---|---|
| EMAIL | Validates email job input; does not send email. |
| PDF | Validates PDF job input; does not generate a PDF. |
| WEBHOOK | Performs HTTP requests and classifies responses into success, retryable failure, or non-retryable failure. |

The webhook handler supports GET, POST, PUT, PATCH, and DELETE requests.

## Project structure

```text
QueuePilot/
├── .github/
│   └── workflows/
│       └── ci.yml
├── backend/
│   ├── src/
│   │   ├── main/
│   │   │   ├── java/com/queuepilot/
│   │   │   │   ├── config/
│   │   │   │   ├── controller/
│   │   │   │   ├── dto/
│   │   │   │   ├── entity/
│   │   │   │   ├── exception/
│   │   │   │   ├── handler/
│   │   │   │   ├── metrics/
│   │   │   │   ├── repository/
│   │   │   │   ├── security/
│   │   │   │   └── service/
│   │   │   └── resources/
│   │   │       └── db/migration/
│   │   └── test/
│   ├── .mvn/
│   ├── mvnw
│   └── pom.xml
├── benchmark-results/
├── docs/
│   ├── architecture.md
│   ├── reliability.md
│   ├── api-design.md
│   ├── database-design.md
│   ├── benchmark-analysis.md
│   └── live-crash-recovery.md
├── scripts/
│   └── benchmark.py
├── docker-compose.yml
├── docker-compose.benchmark.yml
├── .env.example
└── README.md
```

## Getting started

### Prerequisites

- Java 21
- Docker Desktop with Docker Compose
- Git
- OpenSSL and `sha256sum` for the local API-key provisioning example

Docker is also required to run the Testcontainers integration tests.

### 1. Clone the repository

```bash
git clone https://github.com/Giridhar-B/QueuePilot.git
cd QueuePilot
```

### 2. Configure environment variables

Create a local environment file:

```bash
cp .env.example .env
```

Review the database and Redis settings before starting the services.

Do not commit `.env` or expose credentials.

### 3. Start the application

Build the backend image and start the API with three worker containers:

```bash
docker compose up -d --build --scale worker=3
```

The deployment starts:

- PostgreSQL
- Redis
- One API container
- Three worker containers

Flyway applies database migrations during application startup.

### 4. Verify the deployment

Check the running containers:

```bash
docker compose ps
```

Check the API health endpoint:

```bash
curl -i http://localhost:8080/actuator/health
```

A successful response returns HTTP `200 OK`.

## API usage

### Authentication

Requests to protected API endpoints require an API key:

```http
X-API-Key: YOUR_API_KEY
```

The application hashes the supplied key using SHA-256 and looks up the corresponding stored hash.

The following conditions are rejected:

- Missing or invalid API keys.
- Revoked API keys.
- Expired API keys.

The health endpoint is publicly accessible. Other protected endpoints, including application information and metrics, require API-key authentication.

**Account and API-key provisioning:** A production account/API-key provisioning endpoint is not implemented. For local testing, an account and its hashed API key can be created directly in PostgreSQL.

### 1. Create a local account and API key

Run this from the project root in Git Bash:

```bash
set -euo pipefail

RAW_API_KEY="$(openssl rand -hex 32)"
KEY_HASH="$(printf '%s' "$RAW_API_KEY" | sha256sum | awk '{print $1}')"
KEY_PREFIX="${RAW_API_KEY:0:12}"

docker exec -i queuepilot-postgres psql \
  -U queuepilot \
  -d queuepilot \
  -v account_name="QueuePilot Local Account" \
  -v key_prefix="$KEY_PREFIX" \
  -v key_hash="$KEY_HASH" <<'SQL'
INSERT INTO accounts (name)
VALUES (:'account_name')
RETURNING id \gset

INSERT INTO api_keys (account_id, name, key_prefix, key_hash)
VALUES (
    :'id',
    'Local Development Key',
    :'key_prefix',
    :'key_hash'
);

SELECT id AS account_id, name
FROM accounts
WHERE id = :'id';
SQL

echo "Save this API key securely:"
echo "$RAW_API_KEY"
```

The script:

- Generates a random 256-bit API key.
- Computes its SHA-256 hash.
- Creates an account and associated API-key record.
- Stores only the hash in PostgreSQL.
- Prints the raw key once for local use.

Save the key securely. It cannot be recovered from the stored hash.

Never commit or share the raw API key.

### 2. Submit a job

**Endpoint**

```http
POST /api/v1/jobs
```

**Example request**

```bash
curl -i -X POST http://localhost:8080/api/v1/jobs \
  -H "Content-Type: application/json" \
  -H "X-API-Key: YOUR_API_KEY" \
  -H "Idempotency-Key: order-123" \
  -d '{
    "type": "EMAIL",
    "payload": {
      "to": "test@example.com",
      "subject": "QueuePilot test",
      "body": "This is a test job."
    },
    "priority": "HIGH",
    "maxAttempts": 3
  }'
```

**Successful submission response**

The API returns HTTP `202 Accepted` with job information:

```json
{
  "id": "generated-job-uuid",
  "type": "EMAIL",
  "status": "QUEUED",
  "priority": "HIGH",
  "attemptCount": 0,
  "maxAttempts": 3,
  "createdAt": "2026-12-07T12:00:00Z"
}
```

The UUID and timestamp are illustrative. `202 Accepted` confirms that the job was accepted for processing, not that execution has completed.

### Supported API endpoints

| Method | Endpoint | Description |
|---|---|---|
| POST | `/api/v1/jobs` | Submit a job |
| GET | `/api/v1/jobs/{jobId}` | Retrieve a job by ID |
| GET | `/api/v1/jobs` | Retrieve a paginated, account-scoped job list |

The job-list endpoint supports:

- `page`: Page number, default `0`.
- `size`: Page size, default `20`, maximum `100`.
- `status`: Optional job-status filter.

Results are ordered by creation time in descending order.

### Supported request fields

| Field | Description |
|---|---|
| `type` | Registered job handler type |
| `payload` | Job-specific JSON payload |
| `priority` | LOW, NORMAL, HIGH, or CRITICAL |
| `maxAttempts` | Maximum execution attempts, from 1 to 20 |
| `timeoutSeconds` | Job timeout configuration |
| `availableAt` | Optional job availability timestamp |

Defaults include NORMAL priority, 3 maximum attempts, and a 300-second timeout.

The `timeoutSeconds` field is part of the job configuration. The current webhook handler uses a fixed 15-second HTTP request timeout; per-job HTTP timeout enforcement is not yet implemented.

### Idempotency

The optional `Idempotency-Key` header prevents duplicate job submissions within the same account.

- Repeating the same key with an equivalent request returns the existing job.
- Reusing the same key with a different request returns HTTP `409 Conflict`.
- The idempotency key is persisted with the job in PostgreSQL.
- Concurrent duplicate submissions are protected through database-level coordination.

### Relevant error responses

| HTTP status | Meaning |
|---|---|
| `401 Unauthorized` | Missing, invalid, expired, or revoked API key |
| `409 Conflict` | Idempotency key reused with a different request |
| `429 Too Many Requests` | API-key rate limit exceeded; response includes `Retry-After` |
| `503 Service Unavailable` | API-key validation cannot be completed because of a database failure |

## Reliability and recovery

### Transactional outbox

Job creation and outbox-event creation occur within the same database transaction.

This prevents a job from being committed without also recording the event required for publishing.

The publisher claims pending events using database leases and publishes them to Redis Streams.

A publisher crash after publishing but before marking an event as published can result in duplicate message delivery. Consumers rely on durable job state and database claim checks rather than assuming exactly-once message delivery.

### Concurrent job claiming

Workers claim jobs through PostgreSQL transactions and row-level locking using:

```sql
FOR UPDATE SKIP LOCKED
```

A claim token associates an execution attempt with the worker that claimed it. This protects job state from updates made by outdated attempts.

### Retry handling

Retryable execution failures can be rescheduled using exponential backoff:

```text
delay = min(5 × 2^(attemptNumber - 1), 300) seconds
```

This gives the following initial retry delays:

- First retry: 5 seconds
- Second retry: 10 seconds
- Third retry: 20 seconds
- Subsequent retries continue doubling, up to 300 seconds.

Non-retryable failures bypass retry scheduling.

When the maximum number of attempts is exhausted, the job reaches the terminal `DEAD` status. Non-retryable failures can also transition directly to `DEAD`. The job's last error is retained in PostgreSQL.

The `DEAD` status represents application-level dead-letter handling. A separate Redis dead-letter stream is not implemented.

### Worker heartbeats and lease renewal

Workers periodically send heartbeats while executing jobs.

Execution leases are renewed while the worker remains active. If a worker loses its lease, execution is prevented from incorrectly updating the job as a successful completion.

The lease recovery service identifies expired running jobs and makes them eligible for another attempt when retry policy permits.

### Graceful shutdown

Workers support graceful shutdown.

During shutdown, active processing is allowed to drain within the configured shutdown timeout. Heartbeats continue while active jobs are draining so that valid executions do not lose their leases prematurely.

### Redis pending-message recovery

Redis consumer groups track messages that have been delivered but not acknowledged.

QueuePilot supports reclaiming idle pending messages using Redis `XCLAIM`, allowing another worker to process a message left unacknowledged by a failed or unavailable consumer.

### Verified live Docker worker-crash recovery

QueuePilot was tested with a live Docker worker termination to verify that an interrupted job could be recovered and successfully reprocessed by a replacement worker.

**Demonstration scenario:**

1. Started QueuePilot with a single worker container.
2. Submitted a WEBHOOK job targeting `https://httpbin.org/delay/10`.
3. Waited until the job entered the `RUNNING` state.
4. Forcefully terminated the worker container using `docker kill` while the job was executing.
5. Verified that the job remained in PostgreSQL with status `RUNNING` and `attemptCount: 1`.
6. Started a replacement worker container.
7. The lease recovery service detected the expired execution lease and recovered the abandoned job.
8. The job was rescheduled through the outbox and Redis Streams.
9. The replacement worker processed the job successfully.

**Observed recovery log:**

```text
Recovered 1 expired job lease(s)
```

**Final job result:**

| Metric | Observed result |
|---|---|
| Initial status | RUNNING |
| Initial attempt count | 1 |
| Worker termination | Successful |
| Recovery | Successful |
| Final attempt count | 2 |
| Final HTTP status | 200 |
| Webhook result | DELIVERED |
| Final job status | SUCCEEDED |

The job completed successfully on its second attempt after the original worker was terminated.

This demonstrates PostgreSQL-backed job durability, expired-lease recovery, retry scheduling, outbox-based redispatch, and execution by a replacement worker.

**Delivery semantics and external side effects:**

QueuePilot uses at-least-once processing. During worker failure, the original external request may already have reached its destination before the worker is terminated. Consequently, a retry can cause the external side effect to occur more than once.

The live webhook demonstration validates job recovery, but does not establish exactly-once webhook delivery. External integrations should use idempotency mechanisms where duplicate side effects are unacceptable.

Redis pending-message recovery (`XCLAIM`) is verified separately by a Testcontainers integration test.

For the detailed procedure and observed results, see [Live Docker Worker-Crash Recovery](docs/live-crash-recovery.md).

## Worker scaling

QueuePilot supports running multiple worker containers independently of the API.

Start three workers:

```bash
docker compose up -d --scale worker=3
```

Inspect worker logs:

```bash
docker compose logs -f worker
```

Each worker uses its own container identity while sharing PostgreSQL and Redis.

Worker containers run independently, while PostgreSQL coordinates job claiming and Redis Streams provides message transport.

## Benchmark results

QueuePilot includes a reproducible worker-scaling benchmark.

The benchmark compares one worker against three workers using the same workload configuration.

### Results

| Metric | 1 Worker | 3 Workers |
|---|---:|---:|
| Average throughput | 8.26 jobs/sec | 17.92 jobs/sec |
| p50 latency | 10.43 sec | 1.17 sec |
| p95 latency | 19.38 sec | 1.77 sec |
| p99 latency | 20.33 sec | 1.94 sec |
| Successful jobs | 900/900 | 900/900 |
| Duplicate successful executions | 0 | 0 |

The measured workload showed approximately **2.17x throughput** with three workers compared with one worker, corresponding to approximately **72.4% scaling efficiency** relative to a theoretical 3x throughput increase.

The p95 latency was approximately 90.9% lower in the three-worker configuration.

### Benchmark methodology

- Three benchmark runs per worker configuration.
- 300 measured jobs per run.
- 20 warm-up jobs per run.
- 900 measured jobs for each worker configuration.
- EMAIL handler used for the benchmark.
- Maximum execution attempts set to one.
- Throughput and p50, p95, and p99 latency recorded.
- Worker IDs and execution attempts recorded.

Jobs are submitted in a burst for each run. The benchmark measures how quickly the worker configuration drains the submitted workload.

Latency is measured from job creation to job completion using PostgreSQL timestamps. It includes both time spent waiting in the queue and job-processing time.

Throughput is calculated using the number of successfully completed jobs divided by the elapsed interval from the earliest successful job's creation to the latest successful job's completion.

Percentiles are calculated from the measured job latencies.

**Important:** The EMAIL handler currently validates the job payload; it does not send actual email. These results represent a lightweight job-processing validation workload, not real email delivery or a CPU-intensive workload. The latency improvement reflects faster processing of the queued workload and should not be interpreted as a reduction in handler execution time alone.

### Test environment and limitations

All six benchmark runs were performed on the same machine:

- CPU: Intel Core i7-1360P (13th Gen).
- Physical RAM: 15.69 GB.
- Docker allocation: 16 CPUs and approximately 7.6 GiB RAM.

Both worker configurations ran on a single Docker host. These results do not measure multi-host networking or cross-machine coordination.

The single-worker result of 8.26 jobs/sec is an observed result for this specific workload and environment, not a fixed worker capacity. The benchmark did not isolate individual database, Redis, polling, or resource-contention bottlenecks.

For detailed benchmark methodology, calculations, and results, see [Benchmark Analysis](docs/benchmark-analysis.md).

### Reproducing the benchmark

Start the application with one worker:

```bash
docker compose -f docker-compose.yml -f docker-compose.benchmark.yml up -d --build --scale worker=1
```

Run the benchmark three times, using a unique run ID each time:

```bash
python scripts/benchmark.py single-worker-1
python scripts/benchmark.py single-worker-2
python scripts/benchmark.py single-worker-3
```

Scale to three workers:

```bash
docker compose -f docker-compose.yml -f docker-compose.benchmark.yml up -d --scale worker=3
```

Run three more times:

```bash
python scripts/benchmark.py three-workers-1
python scripts/benchmark.py three-workers-2
python scripts/benchmark.py three-workers-3
```

Each benchmark run submits 20 warm-up jobs and 300 measured jobs. The script records the results in PostgreSQL and reports the benchmark metrics.

The recorded benchmark reports are stored in:

```text
benchmark-results/
```

**Note:** These commands submit real jobs to the running application. Use unique run IDs and allow each run to complete before starting another.

## Observability

QueuePilot exposes Spring Boot Actuator endpoints.

| Endpoint | Access |
|---|---|
| `/actuator/health` | Public |
| `/actuator/info` | API key required |
| `/actuator/metrics` | API key required |

Custom Micrometer metrics include:

- `queuepilot.jobs.submitted`
- `queuepilot.jobs.executions`
- `queuepilot.jobs.execution.duration`

Execution metrics include outcome tags to distinguish successful and unsuccessful executions.

Prometheus/Grafana dashboards and a dedicated monitoring UI are not currently included.

## Testing

Run the complete verification suite from the backend directory:

```bash
cd backend
./mvnw clean verify
```

Docker must be running because integration tests use Testcontainers.

### Test coverage

The test suite covers:

- API-key authentication.
- Request validation and payload-size limits.
- Job submission and retrieval.
- Idempotency and concurrent duplicate submissions.
- API-key rate limiting.
- Transactional outbox publishing.
- Redis Streams message consumption.
- Concurrent processing across multiple workers.
- Pending-message recovery using `XCLAIM`.
- Job claiming and claim-token validation.
- Retry scheduling and retry exhaustion.
- Dead-letter job status handling.
- Lease recovery and lease renewal.
- Worker heartbeat behavior.
- Graceful worker shutdown.
- PostgreSQL and Redis integration.

**Latest verified test result:**

| Result | Count |
|---|---:|
| Tests run | 104 |
| Failures | 0 |
| Errors | 0 |
| Skipped | 0 |

The full Maven verification completed successfully.

### Verified live API execution

A live API submission was tested against the Docker deployment.

Observed result:

| Stage | Result |
|---|---|
| API-key authentication | Successful |
| Job submission | HTTP 202 |
| Initial status | QUEUED |
| Worker execution | Successful |
| Final status | SUCCEEDED |
| Attempt count | 1 |

The job and its successful attempt were confirmed directly in PostgreSQL.

## Current limitations

The following capabilities are not yet implemented:

- Production account and API-key provisioning workflow.
- Web-based monitoring dashboard.
- Actual email delivery integration.
- Actual PDF generation.
- Recurring schedule execution.
- Administrative job cancellation and manual retry endpoints.
- Prometheus/Grafana monitoring stack.
- Per-job timeout enforcement.

The webhook handler currently uses a fixed 15-second HTTP request timeout. The `timeoutSeconds` job field does not yet control the actual execution timeout.

The application uses a terminal `DEAD` job status for exhausted or non-retryable jobs; a separate Redis dead-letter stream is not implemented.

The database contains schema structures intended to support some future functionality. Their presence does not mean the corresponding application workflows are implemented.

## Roadmap

- [ ] Add secure account and API-key provisioning.
- [ ] Build a job monitoring dashboard.
- [ ] Implement recurring schedule execution.
- [ ] Add administrative job management APIs.
- [ ] Implement real email and PDF processing integrations.
- [ ] Add a Prometheus/Grafana monitoring stack.
- [ ] Implement per-job timeout enforcement.

## Design goals

QueuePilot explores practical distributed-systems concepts:

- Durable job persistence.
- Transactional event publishing.
- Message-driven processing.
- Concurrent worker execution.
- Retry and failure handling.
- Lease-based recovery.
- Worker heartbeats and graceful shutdown.
- Dead-consumer recovery.
- Idempotent job submission.
- Containerized horizontal worker scaling.
- Integration and concurrency testing.
- Observability through application metrics.

The goal is to build a reliable, extensible foundation for asynchronous job processing while keeping PostgreSQL as the source of truth.