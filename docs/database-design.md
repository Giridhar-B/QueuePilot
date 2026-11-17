# QueuePilot – Database Design

## 1. Overview

QueuePilot uses PostgreSQL as its primary relational database and source of truth.

The database stores client accounts, API credentials, jobs, execution attempts, schedules, and transactional outbox events.

The schema is designed to support:

- Durable job storage
- Multi-account ownership and isolation
- Job execution history
- Retry management
- Idempotent job submission
- Persistent scheduling
- Reliable queue publication
- Worker coordination and crash recovery
- Job cancellation
- Execution monitoring

PostgreSQL maintains the authoritative state of every job. Redis Streams is used only as the message transport layer.

## 2. Database Tables

### 2.1 accounts

Stores client accounts using QueuePilot.

| Column | Type | Constraints | Description |
|---|---|---|---|
| id | UUID | Primary Key | Unique account identifier |
| name | VARCHAR(150) | NOT NULL | Account name |
| created_at | TIMESTAMPTZ | NOT NULL | Account creation time |
| updated_at | TIMESTAMPTZ | NOT NULL | Last update time |

### 2.2 api_keys

Stores API credentials associated with client accounts.

| Column | Type | Constraints | Description |
|---|---|---|---|
| id | UUID | Primary Key | API key identifier |
| account_id | UUID | Foreign Key, NOT NULL | Associated account |
| name | VARCHAR(100) | NOT NULL | API key name |
| key_prefix | VARCHAR(20) | NOT NULL | Non-secret identification prefix |
| key_hash | VARCHAR(255) | NOT NULL, UNIQUE | Cryptographic hash of API key |
| expires_at | TIMESTAMPTZ | NULL | Optional expiration |
| revoked_at | TIMESTAMPTZ | NULL | Revocation time |
| created_at | TIMESTAMPTZ | NOT NULL | Creation time |

Raw API keys are displayed only when generated and are never stored in the database.

API keys are generated using a cryptographically secure random generator. Their hashes are used for authentication.

### 2.3 jobs

Stores submitted background jobs and their current execution state.

| Column | Type | Constraints | Description |
|---|---|---|---|
| id | UUID | Primary Key | Unique job identifier |
| account_id | UUID | Foreign Key, NOT NULL | Job owner |
| schedule_id | UUID | Nullable Foreign Key | Source schedule, if applicable |
| job_type | VARCHAR(100) | NOT NULL | Handler type |
| status | VARCHAR(30) | NOT NULL | Current job status |
| priority | INTEGER | NOT NULL | Execution priority |
| payload | JSONB | NOT NULL | Job input data |
| idempotency_key | VARCHAR(255) | NULL | Client submission idempotency key |
| attempt_count | INTEGER | NOT NULL, DEFAULT 0 | Number of started attempts |
| max_attempts | INTEGER | NOT NULL | Maximum allowed attempts |
| available_at | TIMESTAMPTZ | NOT NULL | Earliest eligible execution time |
| scheduled_for | TIMESTAMPTZ | NULL | Intended execution time for a scheduled job |
| timeout_seconds | INTEGER | NOT NULL | Maximum execution duration |
| worker_id | VARCHAR(150) | NULL | Current worker identifier |
| claim_token | UUID | NULL | Unique identifier for the current execution claim |
| claimed_at | TIMESTAMPTZ | NULL | Time at which the job was claimed |
| lease_expires_at | TIMESTAMPTZ | NULL | Execution lease expiration |
| heartbeat_at | TIMESTAMPTZ | NULL | Last worker heartbeat |
| cancel_requested_at | TIMESTAMPTZ | NULL | Cancellation request timestamp |
| result | JSONB | NULL | Successful execution result |
| last_error | TEXT | NULL | Latest failure information |
| created_at | TIMESTAMPTZ | NOT NULL | Submission time |
| updated_at | TIMESTAMPTZ | NOT NULL | Last update time |
| completed_at | TIMESTAMPTZ | NULL | Final completion time |

Important rules:

- Idempotency keys are unique within an account when provided.
- `attempt_count` increments only when an execution attempt is successfully created.
- `claim_token` identifies the current execution claim and prevents stale workers from updating a job after another worker has reclaimed it.
- `lease_expires_at` determines when an abandoned execution becomes eligible for recovery.
- `cancel_requested_at` supports cooperative cancellation of running jobs.
- `scheduled_for` identifies the intended occurrence time of a schedule-generated job.

### 2.4 job_attempts

Stores the execution history of each job.

| Column | Type | Constraints | Description |
|---|---|---|---|
| id | UUID | Primary Key | Attempt identifier |
| job_id | UUID | Foreign Key, NOT NULL | Associated job |
| attempt_number | INTEGER | NOT NULL | Attempt sequence |
| worker_id | VARCHAR(150) | NOT NULL | Executing worker |
| claim_token | UUID | NOT NULL | Execution claim identifier |
| status | VARCHAR(30) | NOT NULL | Attempt outcome |
| started_at | TIMESTAMPTZ | NOT NULL | Execution start |
| finished_at | TIMESTAMPTZ | NULL | Execution end |
| duration_ms | BIGINT | NULL | Execution duration |
| error_message | TEXT | NULL | Failure message |
| error_type | VARCHAR(150) | NULL | Failure category |
| error_details | JSONB | NULL | Structured failure information |

Each execution attempt is recorded separately.

A unique constraint on `(job_id, attempt_number)` prevents duplicate attempt records for the same attempt number.

Attempt statuses include:

- RUNNING
- SUCCEEDED
- FAILED
- TIMED_OUT

### 2.5 schedules

Stores persistent one-time and recurring job schedules.

| Column | Type | Constraints | Description |
|---|---|---|---|
| id | UUID | Primary Key | Schedule identifier |
| account_id | UUID | Foreign Key, NOT NULL | Schedule owner |
| name | VARCHAR(150) | NOT NULL | Schedule name |
| job_type | VARCHAR(100) | NOT NULL | Handler type |
| payload | JSONB | NOT NULL | Job input |
| schedule_type | VARCHAR(30) | NOT NULL | ONE_TIME or RECURRING |
| cron_expression | VARCHAR(100) | NULL | Recurrence expression |
| timezone | VARCHAR(100) | NOT NULL | Schedule timezone |
| next_run_at | TIMESTAMPTZ | NULL | Next execution time |
| last_run_at | TIMESTAMPTZ | NULL | Previous execution time |
| start_at | TIMESTAMPTZ | NULL | Optional start boundary |
| end_at | TIMESTAMPTZ | NULL | Optional end boundary |
| status | VARCHAR(30) | NOT NULL | Schedule state |
| created_at | TIMESTAMPTZ | NOT NULL | Creation time |
| updated_at | TIMESTAMPTZ | NOT NULL | Last update time |

Schedule statuses include:

- ACTIVE
- PAUSED
- COMPLETED
- CANCELLED

The scheduler identifies due schedules and creates ordinary job records.

Scheduled jobs use the same execution pipeline as manually submitted jobs.

The scheduler creates the job and advances the schedule's `next_run_at` within the same database transaction.

A unique schedule occurrence constraint prevents duplicate jobs from being created for the same scheduled execution time.

### 2.6 outbox_events

Stores events that must be published to Redis Streams.

| Column | Type | Constraints | Description |
|---|---|---|---|
| id | UUID | Primary Key | Event identifier |
| job_id | UUID | Foreign Key, NOT NULL | Associated job |
| event_type | VARCHAR(100) | NOT NULL | Event category |
| payload | JSONB | NOT NULL | Event data |
| created_at | TIMESTAMPTZ | NOT NULL | Event creation time |
| published_at | TIMESTAMPTZ | NULL | Successful publication time |
| lease_owner | VARCHAR(150) | NULL | Current dispatcher |
| lease_expires_at | TIMESTAMPTZ | NULL | Dispatcher lease expiration |
| publish_attempts | INTEGER | NOT NULL, DEFAULT 0 | Publication attempts |
| last_attempt_at | TIMESTAMPTZ | NULL | Last publication attempt time |
| last_error | TEXT | NULL | Latest publication failure |

Outbox events are inserted in the same PostgreSQL transaction as their corresponding job records.

The dispatcher:

1. Identifies eligible unpublished events.
2. Claims events using database-backed locking or leases.
3. Publishes events to Redis Streams.
4. Marks successfully published events.
5. Records failed publication attempts for retry.

Duplicate event publication is possible if the dispatcher crashes after publishing but before marking the event as published. Workers must safely handle duplicate messages.

## 3. Entity Relationships

- One account can own multiple API keys.
- One account can submit multiple jobs.
- One account can own multiple schedules.
- One job can have multiple execution attempts.
- One schedule can generate multiple jobs.
- One job can produce multiple outbox events.
- One schedule-generated job can reference its source schedule.

All account-owned resources must be isolated through account ownership checks.

## 4. Important Database Constraints

The database will enforce the following constraints.

### Primary and foreign keys

- Primary keys on all tables.
- Foreign key relationships between related records.
- Appropriate NOT NULL constraints on mandatory fields.

### Uniqueness

- Unique API key hashes.
- Unique idempotency keys per account when provided.
- Unique attempt numbers per job.
- Unique scheduled occurrences per schedule.

### Validation

- Non-negative attempt counts.
- Positive maximum attempt counts.
- Positive timeout values.
- Valid job statuses.
- Valid schedule types and statuses.
- Valid attempt statuses.
- Valid priority range.

### Idempotency indexes

Unique idempotency keys per account:

```sql
CREATE UNIQUE INDEX uq_jobs_account_idempotency
ON jobs (account_id, idempotency_key)
WHERE idempotency_key IS NOT NULL;
```

Prevent duplicate scheduled job occurrences:

```sql
CREATE UNIQUE INDEX uq_jobs_schedule_occurrence
ON jobs (schedule_id, scheduled_for)
WHERE schedule_id IS NOT NULL;
```

## 5. Important Indexes

Indexes will support common API queries and background processing operations.

### Jobs

- Jobs by account and creation time.
- Jobs by account and status.
- Eligible queued and retry-wait jobs.
- Running jobs with expired execution leases.
- Jobs by schedule and scheduled occurrence.

### Job attempts

- Job attempts by job ID and attempt number.

### Schedules

- Active schedules by next execution time.

### Outbox events

- Unpublished events ordered by creation time.
- Events with expired dispatcher leases.

### API keys

- API keys by key hash.

Partial indexes will be used where appropriate to avoid indexing records that are irrelevant to frequently executed background queries.

## 6. Job Claiming and Execution Coordination

Workers must coordinate through PostgreSQL to prevent concurrent execution of the same job.

The job-claiming process follows these principles:

1. A worker receives a message from Redis Streams.
2. The worker attempts to claim the corresponding eligible job using an atomic database transaction.
3. The claim operation checks job status, execution eligibility and current lease state.
4. A successful claim assigns a worker ID and a unique claim token.
5. The attempt record is created and the job's attempt count is incremented in the same transaction.
6. The worker periodically renews its lease and updates its heartbeat.
7. The worker persists the execution outcome before acknowledging the Redis message.

Database row locking, conditional updates or `FOR UPDATE SKIP LOCKED` will be used to coordinate concurrent workers.

A worker whose claim token is no longer current must not be allowed to update the job's execution state.

## 7. Retry and Failure Recovery

Failed executions are recorded in `job_attempts`.

Retryable failures move the job into `RETRY_WAIT`.

The job's `available_at` timestamp determines when it becomes eligible for another execution.

Retry delays use exponential backoff with configurable limits and jitter.

When the maximum attempt count is reached, the job moves to `FAILED`.

Jobs with expired worker leases are identified by a recovery process and made eligible for safe reprocessing.

Expired leases do not guarantee that the original worker has stopped executing. External side effects must therefore be designed to tolerate duplicate execution where possible.

## 8. Database Design Principles

1. PostgreSQL is the authoritative source of job state.
2. Redis is not used as the permanent job record store.
3. Job attempts are stored separately from the main job record.
4. Account ownership is enforced through application authorization and database queries.
5. JSONB is used for flexible task-specific payloads and results.
6. Database transactions protect critical state transitions.
7. Indexes support efficient job retrieval and background processing.
8. Timestamps use TIMESTAMPTZ to avoid timezone ambiguity.
9. Critical worker operations use atomic database updates.
10. Historical execution records should be preserved.

## 9. Account Provisioning

The initial version will use controlled account provisioning rather than public registration.

- The first account is created through a database seed or controlled administrative setup.
- An API key is generated through a secure provisioning process.
- The raw API key is displayed only once.
- Subsequent API requests authenticate using the generated key.
- Revoked or expired API keys cannot authenticate.

Account deletion must not automatically delete job execution history. A controlled retention or archival process can be introduced later.

## 10. Future Database Considerations

Potential future additions include:

- Job tags and metadata.
- Job dependencies.
- Dead-letter handling.
- Per-account quotas.
- Audit logs.
- Worker registration and health information.
- Job result retention policies.
- Execution cost tracking.

These features are outside the initial implementation scope and can be introduced as the platform evolves.