# Phase 5.2 — Transfer events

Transaction Service owns the producer. The existing API still waits for Account Service to process the payment. Kafka delivers the resulting event independently.

## Enable locally

1. Run `docker compose -f docker-compose.kafka.yml up -d --wait` from the repository root.
2. Add these properties to your existing `$HOME\NexaBank_Config\transaction.env`. Keep the existing client secret.

   ```properties
   KAFKA_EVENTS_ENABLED=true
   KAFKA_BOOTSTRAP_SERVERS=127.0.0.1:9092
   ```

3. Start or restart the banking stack with `.\scripts\start-local.ps1` using the usual SQL Server and Keycloak prerequisites. Flyway V3 creates the outbox. Spring Kafka declares both topics at startup with three partitions and replication factor one. Start the broker first because the lab disables automatic topic creation.
4. In [Kafbat Topics](http://localhost:8090/ui/clusters/nexabank-lab/all-topics), select a topic below and open Messages. The separate lab script writes to different topics.

| Final API status field | Topic | JSON eventType |
| --- | --- | --- |
| COMPLETED | nexabank.transfers.completed | TransferCompleted |
| FAILED | nexabank.transfers.failed | TransferFailed |

The key is the transfer UUID. The JSON includes eventId, eventType, eventVersion (1), transferId, sourceAccountId, targetAccountId, amount, currency, correlationId and occurredAt (UTC). It excludes customer credentials, raw failure text and the idempotency key. Use synthetic transfers only on this plaintext local cluster.

## Verify the flow

For a manual test use two active INR test accounts, a customer token owning the source, and a fresh Idempotency-Key. A new successful transfer changes balances. Repeat the same POST with the same body and key to confirm the original transfer ID and one outbox row. A frozen destination produces a failed event. A denied request or a still-pending transfer produces no outcome event.

Run this query against transaction_db.

```sql
SELECT transfer_id, event_type, created_at, published_at, payload
FROM dbo.transfer_outbox ORDER BY created_at DESC;
```

The publisher is off by default. V3 records newly finalized transfers even while publishing is off. Enabling publishing drains this backlog. No historical terminal transfers are backfilled. Published rows remain in SQL for inspection. Plan retention before long-term use.

## Delivery behavior

The final status and event commit together in transaction_db after the remote posting. A separate scheduled worker polls up to 50 records, waits for Kafka acknowledgement, then sets published_at. A failed send leaves the row pending for another poll. If the process crashes after acknowledgement but before marking the row, a consumer can receive the same eventId twice. Consumers must deduplicate by eventId.

This local implementation assumes one dispatcher. Multiple instances can publish duplicates. A persistently failing first record can block later rows. There is no automatic reconciliation for payments still PENDING or atomic transaction spanning Account Service and Transaction Service.

## Automated verification

With the prerequisites in the [integration guide](../integration-tests/README.md) and the local apache/kafka:4.1.1 image, run the following in PowerShell.

```powershell
.\gradlew.bat test e2eTest -PwithKafka
```

This uses a temporary broker and disposable SQL Server. The standard e2eTest verifies the outbox without requiring Kafka.
