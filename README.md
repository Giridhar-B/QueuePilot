# QueuePilot

A distributed job processing platform built with **Java 21, Spring Boot, PostgreSQL, and Redis Streams**, focused on reliable job submission, concurrent execution, retry handling, and worker crash recovery.

PostgreSQL acts as the durable source of truth, while Redis Streams provides message transport between the publisher and distributed workers.

## Architecture

```mermaid
flowchart TD
    Client[API Client]
    API[Spring Boot API]
    DB[(PostgreSQL)]
    Outbox[Transactional Outbox]
    Publisher[Outbox Publisher]
    Redis[(Redis Streams)]
    Workers[Worker Containers]
    Claim[Job Claim Service]
    Handler[Job Handlers]
    Recovery[Lease Recovery Scheduler]

    Client -->|POST /api/v1/jobs| API
    API -->|Save job and event| DB
    DB --> Outbox
    Publisher -->|Poll unpublished events| DB
    Publisher -->|Publish events| Redis
    Redis --> Workers
    Workers --> Claim
    Claim --> DB
    Workers --> Handler
    Handler -->|Persist execution result| DB
    Recovery -->|Recover expired jobs| DB
```

### Job processing flow

1. A client submits a job through the REST API using an API key.
2. The API validates the request and persists the job.
3. A corresponding outbox event is saved in the same database transaction.
4. The outbox publisher publishes eligible events to Redis Streams.
5. Worker containers consume messages through a Redis consumer group.
6. Workers claim jobs using PostgreSQL row-level locking.
7. Jobs are dispatched to their registered handlers.
8. Execution results and attempt information are persisted in PostgreSQL.
9. Retryable failures can be rescheduled through delayed outbox events.
10. Expired execution leases are recovered so abandoned jobs can be attempted again.

## Tech stack

| Component | Technology |
|---|---|
| Language | Java 21 |
| Backend | Spring Boot |
| Build | Maven |
| Database | PostgreSQL 17 |
| Message transport | Redis Streams |
| Persistence | Spring Data JPA / Hibernate |
| Database migrations | Flyway |
| Authentication | API keys with SHA-256 hashing |
| Containerization | Docker and Docker Compose |
| Testing | JUnit 5, Spring Boot Test, MockMvc |

## Implemented features

- REST API for job submission
- API-key authentication using the `X-API-Key` header
- SHA-256 API-key hashing
- Account-scoped job submission
- Idempotent job submission
- Transactional outbox pattern
- Redis Streams publishing and consumer groups
- Multiple worker containers
- PostgreSQL-based concurrent job claiming
- Persistent job-attempt tracking
- Retry scheduling with exponential backoff
- Worker lease expiration and crash recovery
- Job execution result persistence
- Registered EMAIL, PDF, and WEBHOOK handlers

### Handler behavior

| Handler | Current behavior |
|---|---|
| EMAIL | Validates email job input; does not send email. |
| PDF | Validates PDF job input; does not generate a PDF. |
| WEBHOOK | Performs HTTP requests and classifies responses into success, retryable failure, or non-retryable failure. |

The webhook handler supports GET, POST, PUT, PATCH, and DELETE requests.

## Project structure

```text
QueuePilot/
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
│   │   │   │   ├── repository/
│   │   │   │   ├── security/
│   │   │   │   └── service/
│   │   │   └── resources/
│   │   │       └── db/migration/
│   │   └── test/
│   └── pom.xml
├── docs/
│   ├── architecture.md
│   ├── reliability.md
│   ├── api-design.md
│   └── database-design.md
├── docker-compose.yml
├── .env.example
└── README.md
```

## Getting started

### Prerequisites

- Java 21
- Maven
- Docker Desktop with Docker Compose
- Git
- OpenSSL and `sha256sum` for the local API-key provisioning example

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

### 4. Verify the API

```bash
curl -i http://localhost:8080/actuator/health
```

A successful response returns HTTP `200 OK`.

## API usage

### Authentication

Requests to the job submission endpoint require an API key:

```http
X-API-Key: YOUR_API_KEY
```

The application hashes the supplied key using SHA-256 and looks up the corresponding stored hash. Revoked and expired keys are rejected.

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

### Idempotency

The optional `Idempotency-Key` header prevents duplicate job submissions within the same account.

- Repeating the same key with an equivalent request returns the existing job.
- Reusing the same key with a different request returns HTTP `409 Conflict`.
- The idempotency key is persisted with the job in PostgreSQL.

## Reliability and recovery

### Transactional outbox

Job creation and outbox-event creation occur within the same database transaction.

This prevents a job from being committed without also recording the event required for publishing.

The publisher claims pending events using database leases and publishes them to Redis Streams.

A publisher crash after publishing but before marking an event as published can result in duplicate message delivery. Consumers rely on durable job state and database claim checks rather than assuming exactly-once message delivery.

### Concurrent job claiming

Workers claim jobs through PostgreSQL transactions and row-level locking using `FOR UPDATE SKIP LOCKED`.

A claim token associates an execution attempt with the worker that claimed it. This protects job state from updates made by outdated attempts.

### Retry handling

Retryable execution failures can be rescheduled using exponential backoff:

- Initial delay: 5 seconds
- Maximum delay: 300 seconds

Non-retryable failures are not automatically retried.

### Worker crash recovery

Jobs have execution leases. If a worker disappears while processing a job, its lease eventually expires.

The lease recovery service identifies expired running jobs, marks the affected attempt as timed out, and either schedules another attempt or marks the job as failed when the retry limit is exhausted.

### Verified crash-recovery demonstration

QueuePilot was tested using three Docker worker containers.

During the demonstration:

1. A worker claimed a job and began its first attempt.
2. The worker container was terminated while processing.
3. The execution lease expired.
4. The recovery service marked the first attempt `TIMED_OUT`.
5. Another worker claimed the job.
6. The second attempt completed successfully.

Observed database state:

| Field | Result |
|---|---|
| First attempt | TIMED_OUT |
| Second attempt | SUCCEEDED |
| Final job status | SUCCEEDED |
| Attempt count | 2 |
| Worker containers involved | 2 different workers |

This demonstrates recovery from a worker container failure without losing the persisted job.

## Testing

Run the test suite from the backend directory:

```bash
cd backend
mvn test
```

The tests cover API authentication, job submission, idempotency, persistence, and core processing behavior.

**Latest verified test result:** 72 tests passed, with zero failures, zero errors, and zero skipped tests.

### Verified live execution

A live API submission was also tested against the Docker deployment.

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

- Production account and API-key provisioning workflow
- Web-based monitoring dashboard
- Actual email delivery
- Actual PDF generation
- Recurring schedule execution
- Worker heartbeat and lease renewal
- Administrative job cancellation and manual retry endpoints

The database contains schema structures intended to support some future functionality. Their presence does not mean the corresponding application workflows are implemented.

## Roadmap

- [ ] Add secure account and API-key provisioning
- [ ] Build a job monitoring dashboard
- [ ] Add operational metrics and observability
- [ ] Implement recurring schedule execution
- [ ] Add worker heartbeat and lease renewal
- [ ] Add administrative job management APIs
- [ ] Implement real email and PDF processing integrations

## Design goals

QueuePilot explores practical distributed-systems concepts:

- Durable job persistence
- Transactional event publishing
- Message-driven processing
- Concurrent worker execution
- Retry and failure handling
- Lease-based recovery
- Containerized horizontal worker scaling

The goal is to build a reliable, extensible foundation for asynchronous job processing while keeping PostgreSQL as the source of truth.