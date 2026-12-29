-- One immutable terminal event per transfer. Existing historical rows are not backfilled.
CREATE TABLE dbo.transfer_outbox (
    transfer_id UNIQUEIDENTIFIER NOT NULL PRIMARY KEY REFERENCES dbo.transfers(id),
    event_type VARCHAR(32) NOT NULL,
    payload NVARCHAR(MAX) NOT NULL,
    created_at DATETIME2 NOT NULL DEFAULT SYSUTCDATETIME(),
    published_at DATETIME2 NULL
);

CREATE INDEX ix_transfer_outbox_pending ON dbo.transfer_outbox(created_at, transfer_id)
    INCLUDE (published_at) WHERE published_at IS NULL;
