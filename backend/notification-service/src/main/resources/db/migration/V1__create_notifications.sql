CREATE TABLE dbo.notifications (
    id UNIQUEIDENTIFIER NOT NULL PRIMARY KEY,
    event_id UNIQUEIDENTIFIER NOT NULL,
    event_type VARCHAR(64) NOT NULL CHECK (event_type IN ('TransferCompleted', 'TransferFailed')),
    event_version INT NOT NULL CHECK (event_version > 0),
    transfer_id UNIQUEIDENTIFIER NOT NULL,
    correlation_id VARCHAR(64) NOT NULL,
    recipient_account_id UNIQUEIDENTIFIER NOT NULL,
    channel VARCHAR(8) NOT NULL CHECK (channel IN ('EMAIL', 'SMS')),
    status VARCHAR(16) NOT NULL DEFAULT 'PENDING' CHECK (status IN ('PENDING', 'SENT', 'FAILED')),
    occurred_at DATETIMEOFFSET(6) NOT NULL,
    created_at DATETIMEOFFSET(6) NOT NULL DEFAULT SYSUTCDATETIME(),
    CONSTRAINT uq_notification_delivery UNIQUE (event_id, recipient_account_id, channel)
);

CREATE INDEX ix_notifications_transfer ON dbo.notifications(transfer_id);
