# NexaBank Microservices Platform

A realistic digital banking platform built as a set of independent Spring Boot microservices on Java 21. It is developed in public, phase by phase, to demonstrate how an enterprise system is designed, secured, tested, deployed and operated. It is a simulated bank: all data is synthetic and payments go to a mocked external network.

> **Status:** Phase 5.4 adds [Ledger scaling and rebalancing](docs/transfer-events.md#ledger-scaling). The [standalone Kafka lab](docs/kafka-lab.md) and [security regression suite](integration-tests/README.md) remain available. Keep direct ports private.

## Phase 2 gateway and REST clients

Use `http://localhost:8080` for the public customer, account and transfer APIs.
The Spring MVC gateway forwards JSON requests up to 64 KiB, preserves the
idempotency key and returns relative Location headers. A timeout returns 504
and a connection failure returns 502. Retry uncertain transfers using the
original key and body. Do not automatically retry deposits.

Account and Transaction services use `GATEWAY_URL` for ownership checks. The gateway reads
`CUSTOMER_SERVICE_URL`, `ACCOUNT_SERVICE_URL` and `TRANSACTION_SERVICE_URL`
as origins without trailing slashes. Transaction Service uses `ACCOUNT_SERVICE_URL`
directly for internal posting.
The gateway does not route `/internal/**`. Keep ports 8081–8087 and 8091 private.
Each application imports `BankingSecurity` from the shared `security` module.
Public banking routes require a signed access token from `KEYCLOAK_ISSUER`
(default `http://localhost:8180/realms/nexabank`) with `NEXABANK_AUDIENCE`
(default `nexabank-api`), subject and expiration. Spring Security retrieves
the signing keys from the realm's certs endpoint. The gateway forwards the
validated bearer token, including on the Account Service round trip for KYC.
Realm roles become `ROLE_` authorities.

## Phase 3.6 banking permissions

| Operation | Permitted realm roles |
| --- | --- |
| Register customer | CUSTOMER, BANK_TELLER |
| Read customer profile (including account opening KYC lookup) | CUSTOMER, KYC_OFFICER, BANK_TELLER, BANK_MANAGER |
| Verify or reject KYC | KYC_OFFICER |
| Open, list or read accounts | CUSTOMER |
| Deposit | BANK_TELLER |
| Freeze | BANK_MANAGER |
| Create or read a transfer | CUSTOMER |

Any listed role is sufficient. ADMIN has no automatic banking privileges.
Unlisted operations are denied. Missing or invalid tokens return 401 and
valid API tokens lacking the required role return 403. Service-only posting
uses a separate policy.

Phase 3.7.1 adds the shared `CurrentUser` bean. After JWT validation,
`currentUser.identity()` returns the exact issuer and subject for customer
lookup. `currentUser.hasRole("CUSTOMER")` checks the mapped Spring authority.
Both methods reject internal account-posting tokens. The bean reads the
current request's security context on every call and stores no user data.
Run `.\gradlew.bat :security:test` to check this behavior.

### Phase 3.7.2 — Customer ownership

With a CUSTOMER token, `GET /api/v1/customers/me` returns only `customerId`
and `kycStatus` for the exact JWT issuer and subject. An unlinked login
receives 404. A customer reading `GET /api/v1/customers/{id}` receives
404 for both unknown IDs and other customers. Teller, KYC officer and
manager roles retain profile access by ID. Staff-only tokens receive 403 on /me.

Self-registration stores the validated identity once. A second registration
returns 409. A BANK_TELLER registration always leaves both identity columns
empty, even when the teller also has CUSTOMER. KYC approval does not link
an identity. Never link by email alone.

In Postman's **Customer ownership - read only** folder run steps 1 and 2
as `asha.phase2` (200), then switch to `ram.g` for step 3 (404).
Verify each login with UserInfo. These requests leave the banking workflow's
`customerId` variable unchanged.

### Phase 3.7.3 — Account ownership

Account Service forwards the authenticated JWT to `GET /api/v1/customers/me`
via the gateway before accessing account data. Individual reads query by
account ID and resolved owner. Missing and other customers' accounts both
return 404. Owners can still view frozen accounts. Listing another customer's
accounts returns 404. Opening an account for another customer returns 403.
Opening your own requires VERIFIED KYC (otherwise 422). Identity lookup
failures stop the request before any account query or write.

Run Postman's **Account ownership - read only** folder manually. Use
`asha.phase2` for steps 1–3 (200, needs an existing account), then switch
to `ram.g` and verify UserInfo before steps 4–5 (404). The folder stores
`ownerCustomerId` and `ownerAccountId` separately from the banking workflow.
Teller deposits and manager freezes retain their separate role checks.

### Phase 3.7.4 — Transfer ownership

Use synthetic data only. Stop the old services before upgrading, then start
Account Service before Transaction Service. The internal posting contract
now requires an initiating customer ID. The public transfer body is unchanged.

Transaction Service uses the customer's JWT for gateway lookups of
`/api/v1/customers/me` and the source account (`OWNERSHIP_TIMEOUT` defaults
to 10s per request). A foreign source returns 404 before transfer creation
or replay. The recipient may be a different customer. Only the initiator
can read `GET /api/v1/transfers/{id}`. Account Service authenticates the
posting service separately and checks the stored source owner before
crediting or debiting. It accepts replays only for matching posting details.

Flyway V2 in transaction_db preserves pre-upgrade rows with a NULL initiator.
They return 404 and their keys remain reserved globally (409). Reconcile
old pending payments against processed_transfers by reference before upgrade.
Never resubmit an uncertain payment with a fresh key. New keys are unique
per initiating customer. Retry with the same identity, key and payload.

For manual verification, run step 1 of **Account ownership - read only**
as Asha to set `ownerCustomerId`. In **Transfer ownership**, run steps 1–4
as Asha with one frozen and one active INR account. Keep the source frozen.
The test writes a FAILED transfer without moving funds and checks the replay
and retrieval. Switch to Ram, confirm UserInfo, and run steps 5–6 (both 404).
Use the banking workflow for successful transfers between active accounts.

### Diagnosing transfer timeouts

In Postman, copy the **response** header `X-Correlation-ID`. Each service
propagates the same ID on synchronous business calls. By default each request
gets a new UUID. An optional incoming ID must match `[a-zA-Z0-9._-]{1,64}`.
Use a fresh trace ID for each attempt. Keep the original **Idempotency-Key**
and JSON payload when retrying a transfer.

From PowerShell in the project root, replace the example ID and search all
four service logs. The results include operation names, status or transport
failure, and elapsed milliseconds. Downstream timings include nested calls.

```powershell
$traceId = 'paste-response-id-here'
Select-String -Path .\build\local-logs\*.log -SimpleMatch "correlationId=$traceId "
```

| Environment variable | Default | Request |
|---|---|---|
| GATEWAY_CONNECT_TIMEOUT | 2s | Gateway connection |
| GATEWAY_CUSTOMER_TIMEOUT | 5s | Gateway to Customer |
| CUSTOMER_SERVICE_TIMEOUT | 6s | Account to customer lookup via gateway |
| GATEWAY_ACCOUNT_TIMEOUT | 9s | Gateway to Account |
| OWNERSHIP_TIMEOUT | 10s | Each Transaction ownership lookup via gateway |
| POSTING_TOKEN_TIMEOUT | 3s | Keycloak client credentials on token cache miss |
| ACCOUNT_SERVICE_TIMEOUT | 5s | Transaction to internal Account posting |
| GATEWAY_TRANSFER_TIMEOUT | 32s | Gateway to Transaction |

These are local per-call limits. The transfer route allows 10 + 10 + 3 + 5
seconds plus 4 seconds for processing. Nested calls run within their parent's
wait. Scheduling, database delays and token contention can still exhaust
the outer budget. Set overrides before launching the services and measure
latency under load before choosing production values.

- 503 with "Ownership lookup unavailable" occurs before this attempt creates
  or posts a transfer. Look for `resolve-initiator`, `verify-source`, or
  `resolve-account-owner` and the first failure in the trace.
- 503 with PENDING means the posting outcome has not been confirmed.
  Check `posting-token` and `post-transfer`.
- 504 means the gateway stopped waiting. The transfer could still finish.
  Check the stored result or replay the exact transfer with the same caller
  and key. Never generate a new key to resolve an uncertain payment.

For a read-only role check, request Asha's linked profile as
`asha.phase2` (200) and `bankadmin` (403). For a write permission check
without changing data, PATCH `/api/v1/customers/{id}/kyc` with JSON `{}`.
Expect 403 as Asha and request validation failure (400) as `priya`.
Repeat on ports 8080 and 8081. Verify the selected identity with UserInfo.

Run the Postman banking workflow manually in order. Use a fresh, unlinked CUSTOMER login
for steps 1–2, 4–5 and 7–12, `priya` for step 3 and `ravi` for step 6.
Switch the collection token before each change of role.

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
    A -- "Customer identity and KYC" --> G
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
| ledger-service | 8084 | ledger_db | Append-only journals and entries |
| notification-service | 8091 | `notification_db.notifications` | Notification storage and health checks |

Design points worth reading in the code:

- **Database per service.** Five logical databases on one local SQL Server instance; no cross-database access. Services reference each other's data by ID only.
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
on a fresh installation. Create the `nexabank` realm separately.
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

### Internal transfer authentication

After creating the local realm, run `./scripts/provision-local-posting.ps1`
from PowerShell 7 at the repository root. This creates a confidential
`transaction-service` client with only the client credentials grant and a
dedicated `account-posting` audience. Its generated secret is saved in the
ignored `.env`. Existing clients are never overwritten.

Set **TRANSACTION_CLIENT_SECRET** in the Transaction Service run configuration
only. Gradle does not automatically read `.env`. For a second checkout on
the same machine, use the existing secret for the same realm. To launch from
PowerShell in the configured checkout:

```powershell
$env:TRANSACTION_CLIENT_SECRET = (Get-Content .env | ConvertFrom-StringData).TRANSACTION_CLIENT_SECRET
.\gradlew.bat :backend:transaction-service:bootRun
```

Account Service accepts internal POSTs only with the posting audience and
`azp=transaction-service`. It rejects ordinary customer tokens. Transaction
Service caches its own short-lived token and invalidates it on 401/403.
Authentication outages leave transfers pending for a retry with the same
idempotency key. Use HTTPS outside the local environment.

## Local IntelliJ credentials

Run `./scripts/setup-local-config.ps1` in PowerShell from the repository root.
It creates blank files under `$HOME/NexaBank_Config` outside Git. All checkouts
for this Windows user share the files. Rerunning preserves existing files.
Edit only these local copies. The tracked files in `config/templates` must stay blank.

| File | Value to fill in | IntelliJ run configurations |
| --- | --- | --- |
| `database.env` | Existing SQL Server password in `MSSQL_SA_PASSWORD` | Customer, Account, Transaction |
| `transaction.env` | Existing Keycloak client secret in `TRANSACTION_CLIENT_SECRET` | Transaction only |

In **Run → Edit Configurations → Environment variables**, browse for the files.
Select both for Transaction Service. The gateway needs neither file.
Keep the repository's ignored `.env` for Docker Compose and provisioning.
If the local Keycloak client already exists, copy its secret from that original
`.env` or from the client's Credentials tab. Reuse the existing realm.

## Run the banking services

### Ledger setup for Phase 5.3.2

The SQL Server initialization script includes `ledger_db`. For an existing
installation, run this once with a database administrator account.

```sql
IF DB_ID('ledger_db') IS NULL CREATE DATABASE ledger_db;
```

The configured database user needs migration access to `ledger_db`.
At startup Flyway creates `ledger_journals` and `ledger_entries`, then
Hibernate validates the mappings. SQL Server rejects duplicate event or
transfer IDs, nonpositive amounts, repeated sides or accounts in a journal,
and updates or deletes. The repositories expose reads only.

Follow the [Kafka setup and SQL verification](docs/transfer-events.md#ledger-consumer)
to enable Ledger. Its listener records each completed transfer as a journal
with an equal debit and credit in one database transaction. Ledger has no
public routes and never modifies account balances.

### Daily Docker start and stop on Windows

Once the existing containers are provisioned, open Docker Desktop in Linux
container mode. In the IntelliJ PowerShell terminal at the repository root run

```powershell
.\scripts\docker-local.ps1 start
.\scripts\start-local.ps1
```

At the end of the day finish any transfers, then press Ctrl+C in the
application launcher and wait for it to exit. Run

```powershell
.\scripts\docker-local.ps1 stop
```

Use `.\scripts\docker-local.ps1 status` anytime or append `-WhatIf` to
preview a stop. The script targets the `desktop-linux` context and the
existing `mssql-local`, Keycloak database, Keycloak, Kafka and Kafbat UI
containers by name. It leaves Docker Desktop running and preserves containers
and volumes. Startup checks SQL connectivity, Docker health and the UI on
port 8090. A blank Health column in status means Docker has no built-in
health check for that container. Use `start -TimeoutSeconds 300` for a slow
startup. New machines and renamed Compose projects need initial setup first.

### Notification Service setup

Fresh SQL Server initialization creates `notification_db`. On an existing
server, run this once before launching the updated stack.

```sql
IF DB_ID('notification_db') IS NULL CREATE DATABASE notification_db;
GO
```

Give the configured database user migration access. Flyway creates
`dbo.notifications` and Hibernate checks the mapping at startup.
Each row represents one delivery per event, recipient account and channel.
Two accounts owned by one customer can receive distinct notifications.
The table stores account IDs without email addresses or phone numbers.

Only the health endpoint is exposed. With Kafka enabled the
[independent Notification group](docs/transfer-events.md#notification-consumer)
observes completed and failed transfers. Phase 5.5.2 commits offsets after
logging record metadata. Transfers leave the table empty and send no messages.
Verify with `Invoke-RestMethod http://localhost:8091/actuator/health`
and the following SQL after startup.

```sql
USE notification_db;
SELECT version, script, success FROM dbo.flyway_schema_history;
SELECT COUNT(*) AS notification_count FROM dbo.notifications;
```

### Start all six on Windows

Keep SQL Server and Keycloak running, fill in the two local files above,
and set JAVA_HOME to JDK 21. Stop any individual IntelliJ runs occupying
8080–8084 and 8091. From a PowerShell terminal at the checkout root, run

```powershell
.\scripts\start-local.ps1
```

Gradle builds the executable jars once. The launcher waits for each
`/actuator/health` to report UP before starting the next process, in order
Customer → Account → Transaction → Ledger → Notification → Gateway. Logs are under `build/local-logs`.
Keep the terminal open. Ctrl+C terminates the launched JVMs in reverse order,
so finish any active transfers first. A startup failure also stops this run.
Use `-CheckOnly` to stop automatically after verification or
`-TimeoutSeconds 300` to allow five minutes per service. Health checks
do not verify an authenticated login or transfer.

### Stop and restart one service on Windows

Restart any launcher from before this change once. Keep the new launcher
terminal open. After "All services ready", use a second PowerShell terminal
in the same checkout. For a Ledger downtime test run the commands separately.

```powershell
.\scripts\stop-service.ps1 ledger-service
# Perform the test transfer and check consumer lag before restarting.
.\scripts\start-service.ps1 ledger-service
```

Both commands accept `customer-service`, `account-service`, `transaction-service`,
`ledger-service`, `ledger-service-2`, `ledger-service-3`, `ledger-service-4`, `notification-service` and
`api-gateway`. Use `.\scripts\start-local.ps1 -LedgerInstances 3` for three
Ledger JVMs. The default is one. Keep optional ports 8085–8087 private.
The launcher exchanges requests through
`build/local-control` and controls only its own processes. Stop terminates
the selected JVM immediately, so wait for active work to finish first.
Start uses the built JAR, reloads configuration and waits for health UP.
Repeated starts or stops leave the requested state unchanged. Ctrl+C in
the launcher still stops the stack. Once startup completes, an unexpected
Ledger or Notification exit generates a warning and leaves other services running. An unexpected
exit of any other application stops the stack.
Avoid running Gradle clean while the launcher is active.

### Run individually

```bash
# Set MSSQL_SA_PASSWORD for each service using your existing SQL Server credentials.
# Start one application per terminal. On Windows use .\gradlew.bat instead of ./gradlew.
./gradlew :backend:customer-service:bootRun
./gradlew :backend:account-service:bootRun
./gradlew :backend:transaction-service:bootRun
./gradlew :backend:ledger-service:bootRun
./gradlew :backend:notification-service:bootRun
./gradlew :backend:api-gateway:bootRun
```

Flyway creates each service's tables on first start. The SQL Server image is x86-64; on Apple Silicon Docker runs it under emulation (Rosetta must be enabled).

## Verify it

Restart all six applications. Without a token, verify that GET requests to
`/api/v1/customers/{id}` on 8081, `/api/v1/accounts/{id}` on 8082 and
`/api/v1/transfers/{id}` on 8083 return 401. Public health checks remain available.
Import
`docs/api-documentation/nexabank-gateway.postman_collection.json`.
Use the public `nexabank-postman` client with standard flow, S256 PKCE,
the exact Postman callback URL and a dedicated audience mapper adding
`nexabank-api` to access tokens. Select Use Token after login.
On port 8080 check health without credentials (200), then request
`GET /api/v1/customers/{existing-id}` with No Auth (401) and inherited
OAuth (200). Internal posting at `/internal/v1/accounts/transfers` is
blocked (401 anonymously, 403 with a valid token). The banking workflow
creates synthetic records and moves test funds. The Phase 1 collection
uses direct service ports and does not verify gateway security.

Run the unit tests:

```bash
./gradlew test
```

Health checks: `http://localhost:8081/actuator/health` (and 8082, 8083, 8084, 8091).

## Repository layout

```text
backend/                  api-gateway, customer-service, account-service, transaction-service, ledger-service, notification-service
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
