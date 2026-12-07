ALTER TABLE jobs
    DROP CONSTRAINT chk_job_status;

ALTER TABLE jobs
    ADD CONSTRAINT chk_job_status
    CHECK (status IN (
        'QUEUED',
        'RUNNING',
        'RETRY_WAIT',
        'SUCCEEDED',
        'FAILED',
        'DEAD',
        'CANCELLED'
    ));