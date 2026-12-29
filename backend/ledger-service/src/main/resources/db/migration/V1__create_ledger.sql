CREATE TABLE dbo.ledger_journals (
    id UNIQUEIDENTIFIER NOT NULL PRIMARY KEY,
    event_id UNIQUEIDENTIFIER NOT NULL UNIQUE,
    transfer_id UNIQUEIDENTIFIER NOT NULL UNIQUE,
    event_type VARCHAR(64) NOT NULL,
    event_version INT NOT NULL CHECK (event_version > 0),
    currency CHAR(3) NOT NULL CHECK (currency COLLATE Latin1_General_100_BIN2 LIKE '[A-Z][A-Z][A-Z]'),
    correlation_id VARCHAR(64) NOT NULL,
    occurred_at DATETIMEOFFSET(6) NOT NULL,
    created_at DATETIMEOFFSET(6) NOT NULL DEFAULT SYSUTCDATETIME()
);

CREATE TABLE dbo.ledger_entries (
    id UNIQUEIDENTIFIER NOT NULL PRIMARY KEY,
    journal_id UNIQUEIDENTIFIER NOT NULL REFERENCES dbo.ledger_journals(id),
    account_id UNIQUEIDENTIFIER NOT NULL,
    entry_type VARCHAR(6) NOT NULL CHECK (entry_type COLLATE Latin1_General_100_BIN2 IN ('DEBIT','CREDIT')),
    amount DECIMAL(19,4) NOT NULL CHECK (amount > 0),
    created_at DATETIMEOFFSET(6) NOT NULL DEFAULT SYSUTCDATETIME(),
    CONSTRAINT uq_ledger_side UNIQUE (journal_id, entry_type),
    CONSTRAINT uq_ledger_account UNIQUE (journal_id, account_id)
);

CREATE INDEX ix_ledger_account_history ON dbo.ledger_entries(account_id, created_at, id);
GO

CREATE TRIGGER dbo.ledger_journals_append_only ON dbo.ledger_journals
AFTER UPDATE, DELETE AS
BEGIN
    THROW 51001, 'Ledger journals are append-only', 1;
END;
GO

CREATE TRIGGER dbo.ledger_entries_append_only ON dbo.ledger_entries
AFTER UPDATE, DELETE AS
BEGIN
    THROW 51002, 'Ledger entries are append-only', 1;
END;
GO
