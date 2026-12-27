-- Historical transfers have no verified initiator. Leave them unassigned.
ALTER TABLE dbo.transfers ADD initiating_customer_id UNIQUEIDENTIFIER NULL;
GO

CREATE UNIQUE INDEX ux_transfers_customer_key
    ON dbo.transfers (initiating_customer_id, idempotency_key);

ALTER TABLE dbo.transfers DROP CONSTRAINT uq_transfers_idempotency_key;

-- Preserve legacy rows while rejecting new writes from outdated clients.
ALTER TABLE dbo.transfers WITH NOCHECK ADD CONSTRAINT ck_transfers_initiator
    CHECK (initiating_customer_id IS NOT NULL);
