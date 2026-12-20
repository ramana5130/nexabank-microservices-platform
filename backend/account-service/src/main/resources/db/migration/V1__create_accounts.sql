CREATE TABLE accounts (
    id             UNIQUEIDENTIFIER  NOT NULL CONSTRAINT pk_accounts PRIMARY KEY,
    version        BIGINT            NOT NULL,
    account_number VARCHAR(12)       NOT NULL,
    customer_id    UNIQUEIDENTIFIER  NOT NULL,
    account_type   VARCHAR(20)       NOT NULL,
    currency       CHAR(3)           NOT NULL,
    balance        DECIMAL(19, 4)    NOT NULL,
    status         VARCHAR(20)       NOT NULL,
    created_at     DATETIMEOFFSET(6) NOT NULL,
    updated_at     DATETIMEOFFSET(6) NOT NULL,
    CONSTRAINT uq_accounts_number UNIQUE (account_number),
    -- Last line of defence: the database itself refuses a negative balance.
    CONSTRAINT ck_accounts_balance CHECK (balance >= 0)
);

CREATE INDEX ix_accounts_customer ON accounts (customer_id);

-- Remembers which transfer references were already applied, so a retried posting never moves money twice.
CREATE TABLE processed_transfers (
    reference         UNIQUEIDENTIFIER  NOT NULL CONSTRAINT pk_processed_transfers PRIMARY KEY,
    version           BIGINT            NOT NULL,
    source_account_id UNIQUEIDENTIFIER  NOT NULL,
    target_account_id UNIQUEIDENTIFIER  NOT NULL,
    amount            DECIMAL(19, 4)    NOT NULL,
    currency          CHAR(3)           NOT NULL,
    processed_at      DATETIMEOFFSET(6) NOT NULL
);
