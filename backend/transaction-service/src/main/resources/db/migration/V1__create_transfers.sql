CREATE TABLE transfers (
    id                UNIQUEIDENTIFIER  NOT NULL CONSTRAINT pk_transfers PRIMARY KEY,
    version           BIGINT            NOT NULL,
    idempotency_key   VARCHAR(64)       NOT NULL,
    source_account_id UNIQUEIDENTIFIER  NOT NULL,
    target_account_id UNIQUEIDENTIFIER  NOT NULL,
    amount            DECIMAL(19, 4)    NOT NULL,
    currency          CHAR(3)           NOT NULL,
    status            VARCHAR(20)       NOT NULL,
    failure_reason    NVARCHAR(255)     NULL,
    created_at        DATETIMEOFFSET(6) NOT NULL,
    updated_at        DATETIMEOFFSET(6) NOT NULL,
    CONSTRAINT uq_transfers_idempotency_key UNIQUE (idempotency_key),
    CONSTRAINT ck_transfers_status CHECK (status IN ('PENDING', 'COMPLETED', 'FAILED')),
    CONSTRAINT ck_transfers_amount CHECK (amount > 0)
);

CREATE INDEX ix_transfers_source ON transfers (source_account_id);
CREATE INDEX ix_transfers_target ON transfers (target_account_id);
