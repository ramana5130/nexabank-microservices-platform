ALTER TABLE dbo.customers ADD
    identity_issuer NVARCHAR(512) COLLATE Latin1_General_100_BIN2 NULL,
    identity_subject NVARCHAR(255) COLLATE Latin1_General_100_BIN2 NULL;
GO

ALTER TABLE dbo.customers ADD CONSTRAINT ck_customers_identity_pair CHECK (
    (identity_issuer IS NULL AND identity_subject IS NULL) OR
    (identity_issuer IS NOT NULL AND identity_subject IS NOT NULL
        AND LEN(identity_issuer) > 0 AND LEN(identity_subject) > 0)
);

CREATE UNIQUE NONCLUSTERED INDEX uq_customers_identity
    ON dbo.customers(identity_issuer, identity_subject)
    WHERE identity_issuer IS NOT NULL AND identity_subject IS NOT NULL;
