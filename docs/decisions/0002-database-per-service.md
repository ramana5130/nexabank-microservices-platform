# ADR 0002: Database per service on one local SQL Server instance

- Status: accepted
- Date: 2026-12-20

## Context

Services must own their data so they can evolve and scale independently. Running three SQL Server containers locally would be heavy.

## Decision

Each service has its own logical database (`customer_db`, `account_db`, `transaction_db`) with its own Flyway migrations and its own connection settings. For local development the three databases live on one SQL Server instance. A service never queries another service's database; it calls that service's API and stores the other side's identifiers by value only.

## Alternatives considered

- **Shared schema or shared tables.** Simplest, but couples release cycles and hides dependencies. Rejected.
- **Separate SQL Server instance per service.** The production-like option. Because each service reads its connection settings from environment variables, moving a database to its own instance needs no code change.

## Consequences

- Cross-service business rules (for example, KYC must be verified before an account is opened) are enforced through API calls, not joins.
- Consistency across services needs explicit patterns (idempotency now, saga and outbox in Phase 6).
