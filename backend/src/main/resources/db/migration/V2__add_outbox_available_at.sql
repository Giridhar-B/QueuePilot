ALTER TABLE outbox_events
ADD COLUMN available_at TIMESTAMPTZ NOT NULL DEFAULT NOW();

CREATE INDEX idx_outbox_available
    ON outbox_events(available_at, created_at)
    WHERE published_at IS NULL;
