# NexaBank Microservices Platform

A realistic digital banking platform built as a set of independent Spring Boot microservices on Java 21. It is developed in public, phase by phase, to demonstrate how an enterprise system is designed, secured, tested, deployed and operated. It is a simulated bank: all data is synthetic and payments go to a mocked external network.

> **Status:** Phase 1 (project foundation), release `v0.1.0`. See the [roadmap](#roadmap).

## What Phase 1 delivers

A minimal but real business workflow across three services, each with its own database:

1. Register a customer (KYC starts as `PENDING`).
2. An officer verifies or rejects KYC.
3. A verified customer opens accounts (Account Service asks Customer Service for KYC status).
4. Fund an account, then transfer money between accounts with idempotency and safe retries.

```mermaid
flowchart LR
    Client[Postman / curl] --> C[Customer Service :8081]
    Client --> A[Account Service :8082]
    Client --> T[Transaction Service :8083]
    A -- "KYC check (REST)" --> C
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

## Run it

```bash
# 1. Configure the database password (git-ignored)
cp .env.example .env        # then edit MSSQL_SA_PASSWORD

# 2. Start SQL Server and create the three databases
docker compose up -d

# 3. Export the password for the services (bash/zsh)
set -a; source .env; set +a

# 4. Start the services, one terminal each
./gradlew :backend:customer-service:bootRun
./gradlew :backend:account-service:bootRun
./gradlew :backend:transaction-service:bootRun
```

Flyway creates each service's tables on first start. The SQL Server image is x86-64; on Apple Silicon Docker runs it under emulation (Rosetta must be enabled).

## Verify it

Import `docs/api-documentation/nexabank-phase1.postman_collection.json` into Postman and run the collection in order. Each request has assertions; a green run proves the workflow, idempotent replay, rejection of a reused key, insufficient-funds handling, and final balances.

Run the unit tests:

```bash
./gradlew test
```

Health checks: `http://localhost:8081/actuator/health` (and 8082, 8083).

## Repository layout

```text
backend/                  customer-service, account-service, transaction-service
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
