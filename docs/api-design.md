# QueuePilot – REST API Reference

## 1. API Overview

QueuePilot exposes an authenticated REST API for submitting background jobs, retrieving individual jobs, and listing jobs with pagination and optional status filtering.

### API Conventions

| Property | Current Behavior |
|---|---|
| Base URL | `/api/v1` |
| Data format | JSON |
| Authentication | API key |
| Authentication header | `X-API-Key` |
| Identifier format | UUID |
| Timestamp format | ISO 8601 |
| Job submission | Asynchronous |
| API versioning | URL-based |

Only implemented endpoints are documented as available. Future endpoint designs are listed separately in Section 8.

## 2. Authentication

Clients authenticate using an API key supplied through the `X-API-Key` request header.

Example:

```http
X-API-Key: YOUR_API_KEY
```

The backend hashes the supplied API key using SHA-256 and validates it against the stored credential.

Raw API keys are not stored in PostgreSQL. API key provisioning is currently performed manually through the database rather than through a public API endpoint.

Authenticated requests operate within the account associated with the API key. Job retrieval and listing are scoped to that account.

### 2.1 API Key Validation

The backend validates API keys before allowing access to protected endpoints.

Validation includes:

- Checking whether the supplied key exists.
- Rejecting revoked keys.
- Rejecting expired keys.
- Resolving the account associated with a valid key.

An API key is considered expired when its expiration timestamp is at or before the current time.

The authentication filter returns the following responses for relevant authentication and infrastructure conditions:

| Condition | HTTP Status | Behavior |
|---|---:|---|
| Missing or invalid API key | `401 Unauthorized` | Request is rejected. |
| Expired API key | `401 Unauthorized` | Request is rejected. |
| Revoked API key | `401 Unauthorized` | Request is rejected. |
| API-key validation database failure | `503 Service Unavailable` | Request cannot be authenticated. |
| Rate limit exceeded | `429 Too Many Requests` | Request is rejected with a `Retry-After` header. |

API-key provisioning and revocation are not currently exposed through public management endpoints.

## 3. Implemented API Endpoints

### 3.1 Submit a Job

**POST** `/api/v1/jobs`

Submits a background job for asynchronous processing.

Authentication: Required.

Content type: `application/json`.

#### Request Body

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

#### Request Fields

| Field | Type | Required | Description |
|---|---|---|---|
| `type` | String | Yes | Job handler type. |
| `payload` | Object | Yes | Handler-specific job payload. |
| `priority` | String | No | `LOW`, `NORMAL`, `HIGH`, or `CRITICAL`. |
| `maxAttempts` | Integer | No | Maximum execution attempts; valid range 1–20. |
| `timeoutSeconds` | Integer | No | Configured timeout; valid range 1–86400. |
| `availableAt` | ISO 8601 timestamp | No | Earliest time the job can become eligible for execution. |

Defaults:

- Priority: `NORMAL`
- Maximum attempts: `3`
- Timeout: `300` seconds

The `timeoutSeconds` value is accepted and stored, but per-job timeout enforcement is not implemented in the handlers. The webhook handler currently uses a fixed HTTP request timeout of 15 seconds.

#### Supported Job Types

| Type | Current Behavior |
|---|---|
| `EMAIL` | Validates recipient, subject, and body; does not send email. |
| `PDF` | Validates content and filename; does not generate a PDF. |
| `WEBHOOK` | Executes HTTP requests and classifies responses into success, retryable, or non-retryable outcomes. |

The `WEBHOOK` handler supports GET, POST, PUT, PATCH, and DELETE requests.

#### Optional Idempotency Header

```http
Idempotency-Key: unique-client-request-key
```

Idempotency behavior:

- Keys are scoped to the authenticated account.
- Repeating an equivalent request with the same key returns the existing job.
- Reusing the key with a different request returns `409 Conflict`.
- Requests without an idempotency key are treated as independent submissions.

Request equivalence considers job type, payload, priority, maximum attempts, timeout, and the supplied availability time when present.

#### Successful Response

HTTP `202 Accepted`

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "type": "WEBHOOK",
  "status": "QUEUED",
  "priority": "HIGH",
  "attemptCount": 0,
  "maxAttempts": 3,
  "createdAt": "2026-12-07T10:00:00Z"
}
```

The response indicates that the job has been durably accepted. It does not indicate that execution has completed.

#### Submission Behavior

Job creation and the corresponding `JOB_SUBMITTED` outbox event are persisted within the same PostgreSQL transaction.

An asynchronous dispatcher subsequently publishes the event to Redis Streams for worker consumption.

This transactional approach prevents a committed job from being left without a corresponding publication event because of a failure between database persistence and message publication.

### 3.2 Retrieve a Job

**GET** `/api/v1/jobs/{jobId}`

Retrieves a job by its UUID.

Authentication: Required.

#### Path Parameters

| Parameter | Type | Required | Description |
|---|---|---|---|
| `jobId` | UUID | Yes | Unique job identifier. |

#### Example Request

```http
GET /api/v1/jobs/550e8400-e29b-41d4-a716-446655440000
X-API-Key: YOUR_API_KEY
```

#### Example Response

```json
{
  "id": "550e8400-e29b-41d4-a716-446655440000",
  "type": "WEBHOOK",
  "status": "SUCCEEDED",
  "priority": "HIGH",
  "attemptCount": 1,
  "maxAttempts": 3,
  "createdAt": "2026-12-07T10:00:00Z",
  "completedAt": "2026-12-07T10:00:12Z",
  "result": {
    "status": "DELIVERED",
    "httpStatus": 200
  },
  "lastError": null
}
```

The response illustrates a completed job. Fields such as `completedAt`, `result`, and `lastError` may be null or absent depending on the job's execution state and response DTO.

A job can be retrieved only within the account associated with the authenticated API key.

### 3.3 List Jobs

**GET** `/api/v1/jobs`

Retrieves a paginated list of jobs belonging to the authenticated account.

Authentication: Required.

#### Query Parameters

| Parameter | Description |
|---|---|
| `page` | Requested page. |
| `size` | Number of records per page. |
| `status` | Optional job-status filter. |

#### Example Request

```http
GET /api/v1/jobs?page=0&size=10&status=SUCCEEDED
X-API-Key: YOUR_API_KEY
```

#### Example Response

```json
{
  "content": [
    {
      "id": "550e8400-e29b-41d4-a716-446655440000",
      "type": "WEBHOOK",
      "status": "SUCCEEDED",
      "priority": "HIGH",
      "attemptCount": 1,
      "maxAttempts": 3,
      "createdAt": "2026-12-07T10:00:00Z",
      "completedAt": "2026-12-07T10:00:12Z",
      "result": {
        "status": "DELIVERED",
        "httpStatus": 200
      },
      "lastError": null
    }
  ],
  "page": 0,
  "size": 10,
  "totalElements": 1,
  "totalPages": 1
}
```

The response illustrates a paginated result. Exact pagination metadata and serialized response fields are determined by the application's response DTO.

The endpoint returns jobs belonging to the authenticated account rather than exposing jobs across accounts.

## 4. HTTP Error Handling

The API uses HTTP status codes to communicate request outcomes.

The following table documents the relevant behaviors:

| HTTP Status | Meaning | Example |
|---|---|---|
| `202 Accepted` | Job accepted for asynchronous processing. | Successful job submission. |
| `400 Bad Request` | Request validation failed. | Invalid request fields or payload. |
| `401 Unauthorized` | Authentication failed. | Missing, invalid, expired, or revoked API key. |
| `404 Not Found` | Requested resource is unavailable. | Job not found within the authenticated account. |
| `409 Conflict` | Request conflicts with existing state. | Idempotency key reused with a different request. |
| `429 Too Many Requests` | Rate limit exceeded. | API key exceeded its request limit. |
| `503 Service Unavailable` | Required infrastructure is unavailable. | API-key validation database failure. |

A rate-limit response includes a `Retry-After` header.

The table describes the documented endpoint and authentication behaviors; it does not imply that every endpoint uses a single standardized error response body.

## 5. Job Execution and Reliability Behavior

The following capabilities are implemented internally but are not exposed as public job-management endpoints:

- Database-backed job claiming using PostgreSQL `FOR UPDATE SKIP LOCKED`.
- Execution-attempt persistence.
- Worker coordination using claim tokens and leases.
- Worker heartbeats and lease renewal.
- Retry handling for retryable failures.
- Exponential retry backoff starting at 5 seconds and capped at 300 seconds.
- Redis Streams consumer-group processing.
- Recovery of pending messages using `XCLAIM`.
- Lease-based recovery of abandoned worker executions.
- Graceful worker shutdown.
- Terminal `DEAD` status when retry attempts are exhausted or a failure is non-retryable.

The system uses PostgreSQL as the authoritative source of job state and Redis Streams as the message transport.

The `DEAD` status is an application-level terminal job state. A separate Redis dead-letter stream is not implemented.

Delivery and execution are at-least-once. Duplicate messages and repeated execution attempts are possible. Claim-token validation protects database state from stale workers but cannot guarantee exactly-once external side effects.

## 6. Health and Monitoring

### 6.1 Application Health

**GET** `/actuator/health`

Returns the Spring Boot application health status.

Access: Public.

The health endpoint is permitted without API-key authentication.

### 6.2 Application Information

**GET** `/actuator/info`

Exposes Spring Boot application information.

Access: API key required.

### 6.3 Application Metrics

**GET** `/actuator/metrics`

Exposes available Spring Boot and Micrometer metrics.

Access: API key required.

QueuePilot includes custom Micrometer metrics:

| Metric | Description |
|---|---|
| `queuepilot.jobs.submitted` | Counts submitted jobs. |
| `queuepilot.jobs.executions` | Counts job execution outcomes, tagged by outcome. |
| `queuepilot.jobs.execution.duration` | Records job execution duration, tagged by outcome. |

Execution outcomes currently recorded include:

- `succeeded`
- `failed`
- `lease_lost`

The configured Actuator exposure includes:

```properties
management.endpoints.web.exposure.include=health,info,metrics
```

The `/actuator/health` endpoint is publicly accessible. The `/actuator/info` and `/actuator/metrics` endpoints require API-key authentication.

Prometheus/Grafana dashboards and a dedicated metrics visualization layer are not included.

## 7. Current API Limitations

The following capabilities are not currently exposed through public REST endpoints:

- Retrieve execution-attempt history.
- Cancel a job.
- Manually retry a failed job.
- Create or manage recurring schedules.
- Retrieve dashboard statistics.
- Retrieve queue statistics.
- Provision, list, or revoke API keys.

The database contains scheduling-related structures, but a general-purpose recurring scheduling subsystem is not implemented.

There is no implemented frontend dashboard.

Other implementation limitations include:

- `timeoutSeconds` is accepted but is not dynamically enforced by job handlers.
- EMAIL and PDF handlers validate payloads but do not perform actual email delivery or PDF generation.
- There is no separate Redis dead-letter stream.
- Metrics are exposed through Actuator, but Prometheus/Grafana integration is not included.

## 8. Proposed Future API Endpoints

The following endpoints represent planned API capabilities. They are design proposals, not currently available endpoints.

### 8.1 Execution History

- `GET /api/v1/jobs/{jobId}/attempts` – Retrieve execution history for a job.

### 8.2 Job Control

- `POST /api/v1/jobs/{jobId}/cancel` – Request job cancellation.
- `POST /api/v1/jobs/{jobId}/retry` – Request manual retry of an eligible failed job.

### 8.3 Scheduling

- `POST /api/v1/schedules` – Create a schedule.
- `GET /api/v1/schedules/{scheduleId}` – Retrieve schedule details.
- `GET /api/v1/schedules` – List schedules.
- `PUT /api/v1/schedules/{scheduleId}` – Update a schedule.
- `POST /api/v1/schedules/{scheduleId}/pause` – Pause a schedule.
- `POST /api/v1/schedules/{scheduleId}/resume` – Resume a schedule.
- `DELETE /api/v1/schedules/{scheduleId}` – Deactivate a schedule.

These endpoints require a functioning scheduling subsystem before implementation.

### 8.4 Dashboard and Statistics

- `GET /api/v1/dashboard/statistics` – Retrieve job statistics.
- `GET /api/v1/dashboard/recent-jobs` – Retrieve recent jobs.
- `GET /api/v1/dashboard/queue-statistics` – Retrieve queue statistics.

### 8.5 Future API Improvements

Potential improvements include:

- Consistent error response DTOs.
- OpenAPI documentation.
- API key provisioning and revocation endpoints.
- Additional monitoring and operational metrics.
- More detailed execution and queue observability.

These capabilities should be treated as future work until implemented and tested.

## 9. API Design Principles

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