# ADR 0003: Phase 1 transfers use local consistency inside Account Service

- Status: accepted for Phase 1, superseded in Phase 6
- Date: 2026-12-20

## Context

A transfer must never lose or duplicate money. The target design (Phase 6) coordinates Account, Approval, Ledger and Payment services with a saga and the transactional outbox. Introducing all of that before the services exist would hide the problem the patterns solve.

## Decision

In Phase 1, Transaction Service records the transfer and calls Account Service once. Account Service debits and credits both accounts in a single local database transaction, guarded by:

- optimistic locking (`@Version`) so concurrent updates cannot silently overwrite each other;
- a database `CHECK (balance >= 0)` as a last line of defence;
- a `processed_transfers` table keyed by the transfer reference, so a retried posting is applied at most once.

Transaction Service never holds a database transaction across the remote call. If the outcome is unknown it leaves the transfer `PENDING`, and a retry with the same `Idempotency-Key` re-sends the same reference.

## Consequences

- Correct and simple for same-database transfers, and demonstrates idempotency end to end.
- Balance changes and the transfer record are in different databases, so there is a window where Account Service has applied a posting but Transaction Service has not yet recorded `COMPLETED`. The retry path closes it; Phase 6 closes it structurally with the outbox and saga.
- Direct balance mutation is replaced by ledger-driven postings in Phase 6.
