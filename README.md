# NexaBank Microservices Platform

A realistic digital banking platform built as a set of independent Spring Boot microservices on Java 21. It is developed in public, phase by phase, to demonstrate how an enterprise system is designed, secured, tested, deployed and operated. It is a simulated bank: all data is synthetic and payments go to a mocked external network.

> **Status:** Phase 2 merged. Phase 3.1 adds local identity infrastructure. The banking APIs still allow unauthenticated requests.

## Phase 2 gateway and REST clients

Use `http://localhost:8080` for the public customer, account and transfer APIs.
The Spring MVC gateway forwards JSON requests up to 64 KiB, preserves the
idempotency key and returns relative Location headers. A timeout returns 504
and a connection failure returns 502. Retry uncertain transfers using the
original key and body. Do not automatically retry deposits.

Account Service uses `GATEWAY_URL` for KYC. The gateway reads
`CUSTOMER_SERVICE_URL`, `ACCOUNT_SERVICE_URL` and `TRANSACTION_SERVICE_URL`
as origins without trailing slashes. Transaction Service uses `ACCOUNT_SERVICE_URL`
directly for internal posting. Both service clients use Spring HTTP interfaces.
The gateway does not route `/internal/**`. Keep ports 8081–8083 private.
Authentication and authorization are planned for Phase 3.

## What Phase 1 delivers

A minimal but real business workflow across three services, each with its own database:

1. Register a customer (KYC starts as `PENDING`).
2. An officer verifies or rejects KYC.
3. A verified customer opens accounts (Account Service asks Customer Service for KYC status).
4. Fund an account, then transfer money between accounts with idempotency and safe retries.

```mermaid
flowchart LR
    Client[Postman / curl] --> G[API Gateway :8080]
    G --> C[Customer Service :8081]
    G --> A[Account Service :8082]
    G --> T[Transaction Service :8083]
    A -- "KYC check" --> G
    T -- "post transfer (REST)" --> A
    C --- CDB[(customer_db)]
    A --- ADB[(account_db)]
    T --- TDB[(transaction_db)]
```

| Service | Port | Owns | Responsibility |
| --- | --- | --- | --- |
| customer-service | 8081 | `customer_db.customers` | Customer profile and KYC state |
| account-service | 8082 | `account_db.accounts`, `processed_transfers` | Accounts, balances, atomic transfer posting |
| transaction-service | 8083 | `transaction_db.transfers` | Transfer lifecycle, idempotency keys |

Design points worth reading in the code:

- **Database per service.** Three logical databases on one local SQL Server instance; no cross-database access. Services reference each other's data by ID only.
- **Idempotent transfers.** `POST /api/v1/transfers` requires an `Idempotency-Key`. A repeat returns the stored result; the same key with a different body is rejected.
- **Safe retries after failure.** Transaction Service never calls Account Service inside a database transaction. If the outcome is unknown (timeout), the transfer stays `PENDING` and a retry re-sends the same reference, which Account Service applies at most once.
- **Local consistency, deliberately.** Both balance changes happen in one Account Service transaction, with optimistic locking and a database `CHECK (balance >= 0)`. Phase 6 replaces this with a saga and outbox; see [ADR 0003](docs/decisions/0003-phase1-local-consistency.md).
- **Clean API boundary.** DTOs only (never entities), Bean Validation, RFC 9457 problem responses, Flyway migrations.

## Prerequisites

- JDK 21
- Docker with Compose
- Postman (or curl)

## Phase 3.1 local setup

Keep the existing SQL Server running on localhost:1433. On this workstation
it is the independent Docker container `mssql-local` with `customer_db`,
`account_db` and `transaction_db`. Keep the existing Spring database
credentials in your IDE or environment. Compose does not manage this container.

On a fresh checkout, copy `.env.example` to `.env` once and fill in two
different random passwords. Preserve any existing `.env`.

```powershell
docker compose up -d --wait
docker compose ps
```

Open [Keycloak Admin Console](http://localhost:8180/admin/) using
`KC_BOOTSTRAP_ADMIN_USERNAME` and `KC_BOOTSTRAP_ADMIN_PASSWORD` from `.env`.
This is a local development server. Only the master realm is expected
on a fresh installation. Create the `nexabank` realm separately. Spring Security integration is pending.
PostgreSQL is internal to Compose. The named volume persists identity data
across `docker compose down` and subsequent starts. Bootstrap credentials
apply on first initialization. Editing the file does not reset existing passwords.

Only for machines **without** SQL Server on 1433, set `MSSQL_SA_PASSWORD`
in `.env` and run the optional stack with
`docker compose -f docker-compose.yml -f docker-compose.sqlserver.yml up -d`.
This provisions the three banking databases. Use the same file pair for shutdown.

### Local employee test users

In the `nexabank` realm, create the non-composite realm roles listed below.
With the local bootstrap administrator available, run
`./scripts/provision-local-employees.ps1` from PowerShell 7.
The script saves generated passwords and Keycloak IDs in the ignored `.env`.
Rerunning it checks existing mappings without resetting passwords. It refuses
to adopt users whose IDs are missing from the local configuration.

| Username | Application role | Password variable |
| --- | --- | --- |
| priya | KYC_OFFICER | NEXABANK_PRIYA_PASSWORD |
| ravi | BANK_TELLER | NEXABANK_RAVI_PASSWORD |
| anjali | BANK_MANAGER | NEXABANK_ANJALI_PASSWORD |
| bankadmin | ADMIN | NEXABANK_BANKADMIN_PASSWORD |

These identities have no banking customer records. The application ADMIN
role grants no Keycloak administration privileges.

## Run the banking services

```bash
# Set MSSQL_SA_PASSWORD for each service using your existing SQL Server credentials.
# Start one application per terminal. On Windows use .\gradlew.bat instead of ./gradlew.
./gradlew :backend:customer-service:bootRun
./gradlew :backend:account-service:bootRun
./gradlew :backend:transaction-service:bootRun
./gradlew :backend:api-gateway:bootRun
```

Flyway creates each service's tables on first start. The SQL Server image is x86-64; on Apple Silicon Docker runs it under emulation (Rosetta must be enabled).

## Verify it

For Phase 2, set all three Postman collection variables (`customerUrl`,
`accountUrl`, `transactionUrl`) to `http://localhost:8080` before running.
Check `GET /actuator/health` on 8080 and confirm that
`POST /internal/v1/accounts/transfers` on 8080 returns 404.

Import `docs/api-documentation/nexabank-phase1.postman_collection.json` into Postman and run the collection in order. Each request has assertions; a green run proves the workflow, idempotent replay, rejection of a reused key, insufficient-funds handling, and final balances.

Run the unit tests:

```bash
./gradlew test
```

Health checks: `http://localhost:8081/actuator/health` (and 8082, 8083).

## Repository layout

```text
backend/                  api-gateway, customer-service, account-service, transaction-service
infrastructure/docker/    SQL Server database initialisation
docs/decisions/           Architecture Decision Records
docs/api-documentation/   Postman collection
docs/architecture/        C4 and sequence diagrams (added as phases land)
docker-compose.yml        Local infrastructure
```

## Roadmap

| Phase | Release | Focus |
| --- | --- | --- |
| 1 | v0.1 | Foundation: three services, SQL Server, first workflow (this release) |
| 2 | v0.2 | API Gateway, declarative REST clients |
| 3 | v0.3 | Keycloak, OAuth 2.0 / OIDC, JWT, RBAC, resource ownership |
| 5 | v0.4 | Kafka events, retries, dead-letter topics; Ledger and Approval services |
| 4 | v0.5 | Redis caching and idempotency store |
| 6 | v0.6 | Saga, transactional outbox, compensation |
| 7 | v0.7 | Resilience: circuit breaker, retry, bulkhead, rate limiting |
| 9 | v0.8 | React frontend |
| 10-11 | v0.9 | Observability, Docker images, CI/CD |
| 12 | v1.0 | Production readiness |

## License

MIT. See [LICENSE](LICENSE).
