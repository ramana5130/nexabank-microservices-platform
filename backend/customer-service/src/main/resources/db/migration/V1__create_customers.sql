CREATE TABLE customers (
    id            UNIQUEIDENTIFIER NOT NULL CONSTRAINT pk_customers PRIMARY KEY,
    version       BIGINT           NOT NULL,
    first_name    NVARCHAR(100)    NOT NULL,
    last_name     NVARCHAR(100)    NOT NULL,
    email         NVARCHAR(255)    NOT NULL,
    phone         NVARCHAR(30)     NULL,
    date_of_birth DATE             NOT NULL,
    kyc_status    VARCHAR(20)      NOT NULL,
    kyc_reason    NVARCHAR(255)    NULL,
    created_at    DATETIMEOFFSET(6) NOT NULL,
    updated_at    DATETIMEOFFSET(6) NOT NULL,
    CONSTRAINT uq_customers_email UNIQUE (email),
    CONSTRAINT ck_customers_kyc_status CHECK (kyc_status IN ('PENDING', 'VERIFIED', 'REJECTED'))
);
