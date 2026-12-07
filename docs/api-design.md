# QueuePilot – REST API Reference

## 1. API Overview

QueuePilot currently exposes an authenticated REST API for submitting background jobs.

### API conventions

| Property | Current behavior |
|---|---|
| Base URL | `/api/v1` |
| Data format | JSON |
| Authentication | API key |
| Authentication header | `X-API-Key` |
| Identifier format | UUID |
| Timestamp format | ISO 8601 |
| Job submission | Asynchronous |
| API versioning | URL-based |

Only implemented endpoints are documented as available. Future endpoint designs are listed separately in Section 7.

## 2. Authentication

Clients authenticate using an API key supplied through the `X-API-Key` request header.

Example:

```http
X-API-Key: qp_live_your_api_key
```

The backend hashes the supplied API key using SHA-256 and validates it against the stored credential.

Raw API keys are not stored in PostgreSQL. API key provisioning is currently performed manually through the database rather than through a public API endpoint.

Authenticated requests operate within the account associated with the API key.

## 3. Implemented API Endpoints

### 3.1 Submit a Job

**POST** `/api/v1/jobs`

Submits a background job for asynchronous processing.

Authentication: Required.

Content type: `application/json`.

#### Request body

```json
{
  "type": "WEBHOOK",
  "payload": {
    "url": "https://example.com/webhook",
    "method": "POST",
    "body": {
      "event": "job.completed"
    }
  },
  "priority": "HIGH",
  "maxAttempts": 3,
  "timeoutSeconds": 60,
  "availableAt": null
}
```

#### Request fields

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | String | Yes | Job handler type |
| `payload` | Object | Yes | Handler-specific job payload |
| `priority` | String | No | LOW, NORMAL, HIGH, or CRITICAL |
| `maxAttempts` | Integer | No | Maximum attempts; valid range 1–20 |
| `timeoutSeconds` | Integer | No | Configured timeout; valid range 1–86400 |
| `availableAt` | ISO 8601 timestamp | No | Earliest time the job can become eligible for execution |

Defaults:

- Priority: `NORMAL`
- Maximum attempts: `3`
- Timeout: `300` seconds

The supported job types currently include:

| Type | Current behavior |
|---|---|
| EMAIL | Validates recipient, subject, and body; does not send email |
| PDF | Validates content and filename; does not generate a PDF |
| WEBHOOK | Executes HTTP requests and classifies responses into success, retryable, or non-retryable outcomes |

The `WEBHOOK` handler supports GET, POST, PUT, PATCH, and DELETE requests.

#### Optional idempotency header

```http
Idempotency-Key: unique-client-request-key
```

Idempotency behavior:

- Keys are scoped to the authenticated account.
- Repeating an equivalent request with the same key returns the existing job.
- Reusing the key with a different request returns `409 Conflict`.
- Requests without an idempotency key are treated as independent submissions.

Request equivalence considers job type, payload, priority, maximum attempts, timeout, and the supplied availability time when present.

#### Successful response

HTTP `202 Accepted`

```json
{
  "id": "job-uuid",
  "type": "WEBHOOK",
  "status": "QUEUED",
  "priority": "HIGH",
  "attemptCount": 0,
  "maxAttempts": 3,
  "createdAt": "2026-12-07T10:00:00Z"
}
```

The response indicates that the job has been durably accepted. It does not indicate that execution has completed.

#### Submission behavior

Job creation and the corresponding `JOB_SUBMITTED` outbox event are persisted within the same PostgreSQL transaction.

An asynchronous dispatcher subsequently publishes the event to Redis Streams for worker consumption.

## 4. Job Execution and Reliability Behavior

The following capabilities are implemented internally but are not exposed as public job-management endpoints.

- Database-backed job claiming using PostgreSQL `FOR UPDATE SKIP LOCKED`.
- Execution-attempt persistence.
- Worker coordination using claim tokens and leases.
- Retry handling for retryable failures.
- Exponential retry backoff starting at 5 seconds and capped at 300 seconds.
- Redis Streams consumer-group processing.
- Recovery of pending messages.
- Lease-based recovery of abandoned worker executions.

The system uses PostgreSQL as the authoritative source of job state and Redis Streams as the message transport.

Delivery and execution are not exactly-once. Duplicate messages and repeated execution attempts are possible.

## 5. Health and Monitoring

### 5.1 Application Health

**GET** `/actuator/health`

Returns the Spring Boot application health status.

This endpoint has been tested and returns HTTP 200 when the application is healthy.

Other Actuator endpoints should not be assumed to be publicly available or configured for client use.

## 6. Current API Limitations

The following capabilities are not currently exposed through public REST endpoints:

- Retrieve an individual job.
- List and filter jobs.
- Retrieve execution-attempt history.
- Cancel a job.
- Manually retry a failed job.
- Create or manage schedules.
- Retrieve dashboard statistics.
- Retrieve queue statistics.
- Provision or revoke API keys.

The database contains scheduling-related structures, but a general-purpose scheduling subsystem is not implemented.

There is no implemented frontend dashboard.

## 7. Proposed Future API Endpoints

The following endpoints represent planned API capabilities. They are design proposals, not currently available endpoints.

### 7.1 Job Retrieval

- `GET /api/v1/jobs/{jobId}` – Retrieve job details.
- `GET /api/v1/jobs` – List jobs with filtering and pagination.
- `GET /api/v1/jobs/{jobId}/attempts` – Retrieve execution history.

### 7.2 Job Control

- `POST /api/v1/jobs/{jobId}/cancel` – Request job cancellation.
- `POST /api/v1/jobs/{jobId}/retry` – Request manual retry of an eligible failed job.

### 7.3 Scheduling

- `POST /api/v1/schedules` – Create a schedule.
- `GET /api/v1/schedules/{scheduleId}` – Retrieve schedule details.
- `GET /api/v1/schedules` – List schedules.
- `PUT /api/v1/schedules/{scheduleId}` – Update a schedule.
- `POST /api/v1/schedules/{scheduleId}/pause` – Pause a schedule.
- `POST /api/v1/schedules/{scheduleId}/resume` – Resume a schedule.
- `DELETE /api/v1/schedules/{scheduleId}` – Deactivate a schedule.

These endpoints require a functioning scheduling subsystem before implementation.

### 7.4 Dashboard and Statistics

- `GET /api/v1/dashboard/statistics` – Retrieve job statistics.
- `GET /api/v1/dashboard/recent-jobs` – Retrieve recent jobs.
- `GET /api/v1/dashboard/queue-statistics` – Retrieve queue statistics.

### 7.5 Future API Improvements

Potential improvements include:

- Consistent error response DTOs.
- Pagination and filtering for collection endpoints.
- OpenAPI documentation.
- API key provisioning and revocation endpoints.
- Rate limiting.
- Additional monitoring and operational metrics.

These capabilities should be treated as future work until implemented and tested.

## 8. API Design Principles

1. Use versioned REST endpoints.
2. Authenticate client requests using API keys.
3. Validate requests before job submission.
4. Enforce account-level resource isolation.
5. Return appropriate HTTP status codes.
6. Keep job submission asynchronous.
7. Persist job state and outbox events transactionally.
8. Preserve execution-attempt history.
9. Design for duplicate message delivery.
10. Avoid exposing credentials, secrets, or internal implementation details in API responses.
