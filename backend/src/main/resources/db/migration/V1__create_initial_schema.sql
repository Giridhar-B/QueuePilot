
-- 1. Accounts
-- Stores clients using QueuePilot.

CREATE TABLE accounts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    name VARCHAR(150) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

-- 2. API keys
-- Stores hashed API credentials belonging to an account.

CREATE TABLE api_keys (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id UUID NOT NULL REFERENCES accounts(id),
    name VARCHAR(100) NOT NULL,
    key_prefix VARCHAR(20) NOT NULL,
    key_hash VARCHAR(255) NOT NULL UNIQUE,
    expires_at TIMESTAMPTZ,
    revoked_at TIMESTAMPTZ,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW()
);

CREATE INDEX idx_api_keys_account_id
    ON api_keys(account_id);



-- 3. Schedules
-- Stores one-time and recurring job schedules.

CREATE TABLE schedules (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id UUID NOT NULL REFERENCES accounts(id),
    name VARCHAR(150) NOT NULL,
    job_type VARCHAR(100) NOT NULL,
    payload JSONB NOT NULL,
    schedule_type VARCHAR(30) NOT NULL,
    cron_expression VARCHAR(100),
    timezone VARCHAR(100) NOT NULL,
    next_run_at TIMESTAMPTZ,
    last_run_at TIMESTAMPTZ,
    start_at TIMESTAMPTZ,
    end_at TIMESTAMPTZ,
    status VARCHAR(30) NOT NULL,
    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),

    CONSTRAINT chk_schedule_type
        CHECK (schedule_type IN ('ONE_TIME', 'RECURRING')),

    CONSTRAINT chk_schedule_status
        CHECK (status IN ('ACTIVE', 'PAUSED', 'COMPLETED', 'CANCELLED')),

    CONSTRAINT chk_schedule_date_range
        CHECK (end_at IS NULL OR start_at IS NULL OR end_at >= start_at)
);

CREATE INDEX idx_schedules_account_id
    ON schedules(account_id);

CREATE INDEX idx_schedules_due
    ON schedules(next_run_at)
    WHERE status = 'ACTIVE';



-- 4. Jobs
-- Stores submitted jobs and their current execution state.

CREATE TABLE jobs (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    account_id UUID NOT NULL REFERENCES accounts(id),
    schedule_id UUID REFERENCES schedules(id),

    job_type VARCHAR(100) NOT NULL,
    status VARCHAR(30) NOT NULL,
    priority INTEGER NOT NULL DEFAULT 2,
    payload JSONB NOT NULL,

    idempotency_key VARCHAR(255),
    attempt_count INTEGER NOT NULL DEFAULT 0,
    max_attempts INTEGER NOT NULL DEFAULT 3,

    available_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    scheduled_for TIMESTAMPTZ,
    timeout_seconds INTEGER NOT NULL DEFAULT 300,

    worker_id VARCHAR(150),
    claim_token UUID,
    claimed_at TIMESTAMPTZ,
    lease_expires_at TIMESTAMPTZ,
    heartbeat_at TIMESTAMPTZ,

    cancel_requested_at TIMESTAMPTZ,
    result JSONB,
    last_error TEXT,

    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    updated_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    completed_at TIMESTAMPTZ,

    CONSTRAINT chk_job_status
        CHECK (status IN (
            'QUEUED', 'RUNNING', 'RETRY_WAIT',
            'SUCCEEDED', 'FAILED', 'CANCELLED'
        )),

    CONSTRAINT chk_job_priority
        CHECK (priority BETWEEN 1 AND 4),

    CONSTRAINT chk_job_attempt_count
        CHECK (attempt_count >= 0),

    CONSTRAINT chk_job_max_attempts
        CHECK (max_attempts > 0),

    CONSTRAINT chk_job_timeout
        CHECK (timeout_seconds > 0),

    CONSTRAINT chk_job_schedule
        CHECK (schedule_id IS NULL OR scheduled_for IS NOT NULL)
);

-- Prevent duplicate submissions within an account.
CREATE UNIQUE INDEX uq_jobs_account_idempotency
    ON jobs(account_id, idempotency_key)
    WHERE idempotency_key IS NOT NULL;

-- Prevent duplicate occurrences of a scheduled job.
CREATE UNIQUE INDEX uq_jobs_schedule_occurrence
    ON jobs(schedule_id, scheduled_for)
    WHERE schedule_id IS NOT NULL;

-- Support account-based job listing.
CREATE INDEX idx_jobs_account_created
    ON jobs(account_id, created_at DESC);

-- Support account-based filtering by status.
CREATE INDEX idx_jobs_account_status
    ON jobs(account_id, status);

-- Help workers find eligible jobs.
CREATE INDEX idx_jobs_eligible
    ON jobs(priority DESC, available_at, created_at)
    WHERE status IN ('QUEUED', 'RETRY_WAIT');

-- Help recover jobs abandoned by workers.
CREATE INDEX idx_jobs_expired_leases
    ON jobs(lease_expires_at)
    WHERE status = 'RUNNING';



-- 5. Job attempts
-- Stores the execution history of each job.

CREATE TABLE job_attempts (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    job_id UUID NOT NULL REFERENCES jobs(id),
    attempt_number INTEGER NOT NULL,
    worker_id VARCHAR(150) NOT NULL,
    claim_token UUID NOT NULL,
    status VARCHAR(30) NOT NULL,

    started_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    finished_at TIMESTAMPTZ,
    duration_ms BIGINT,

    error_message TEXT,
    error_type VARCHAR(150),
    error_details JSONB,

    CONSTRAINT uq_job_attempt_number
        UNIQUE (job_id, attempt_number),

    CONSTRAINT chk_attempt_number
        CHECK (attempt_number > 0),

    CONSTRAINT chk_attempt_status
        CHECK (status IN (
            'RUNNING', 'SUCCEEDED', 'FAILED', 'TIMED_OUT'
        )),

    CONSTRAINT chk_attempt_duration
        CHECK (duration_ms IS NULL OR duration_ms >= 0),

    CONSTRAINT chk_attempt_finish_time
        CHECK (finished_at IS NULL OR finished_at >= started_at)
);

CREATE INDEX idx_job_attempts_job_id
    ON job_attempts(job_id, attempt_number);



-- 6. Outbox events
-- Stores events waiting to be published to Redis Streams.

CREATE TABLE outbox_events (
    id UUID PRIMARY KEY DEFAULT gen_random_uuid(),
    job_id UUID NOT NULL REFERENCES jobs(id),
    event_type VARCHAR(100) NOT NULL,
    payload JSONB NOT NULL,

    created_at TIMESTAMPTZ NOT NULL DEFAULT NOW(),
    published_at TIMESTAMPTZ,

    lease_owner VARCHAR(150),
    lease_expires_at TIMESTAMPTZ,

    publish_attempts INTEGER NOT NULL DEFAULT 0,
    last_attempt_at TIMESTAMPTZ,
    last_error TEXT,

    CONSTRAINT chk_outbox_publish_attempts
        CHECK (publish_attempts >= 0)
);

-- Find events that are waiting to be published.
CREATE INDEX idx_outbox_unpublished
    ON outbox_events(created_at)
    WHERE published_at IS NULL;

-- Find events whose dispatcher lease has expired.
CREATE INDEX idx_outbox_expired_leases
    ON outbox_events(lease_expires_at)
    WHERE published_at IS NULL
      AND lease_expires_at IS NOT NULL;
