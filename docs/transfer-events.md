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

## Ledger consumer

The Windows launcher forwards the two Kafka properties above from
`transaction.env` to Ledger. For individual runs set those same two environment
variables in Ledger's run configuration. Keep the Transaction client secret
private to Transaction. Consumption defaults to off.

The group `nexabank-ledger-v1` reads only `nexabank.transfers.completed`.
On first startup it reads retained events from the earliest available offset.
Later runs resume from committed offsets. Use a dedicated test broker with
synthetic data. There is no need to send another transfer to test a backlog.

Ledger validates the key and v1 payload, then commits a journal, source debit
and destination credit together. Kafka records the offset after that commit.
A crash between commits can replay an event. A matching event and transfer
with the same accounts, currency and amount returns without writing again.
Conflicting IDs fail the unique constraints.

## Ledger retries and dead letters (5.3.3–5.3.4)

Malformed JSON, invalid events and database integrity violations go directly
to `nexabank.ledger.transfers.completed.dlt`. Other posting failures get an
initial attempt and three blocking retries after 1, 2 and 4 seconds. A restart
can reset the attempt count. The DLT has three partitions like the source.
Ledger sends the original string key and value to the same partition number
with UTF-8 headers `source-topic`, `source-partition`, `source-offset` and
`failure-class`. The listener waits for broker acknowledgement before advancing
past the failed record. If publication fails, consumption can stall. A crash
between publication and offset commit can duplicate a dead letter.

A dead letter means Ledger could not record an event. The payment may already
have completed. Business rejections still go to `nexabank.transfers.failed`.
Monitor the DLT even when consumer lag is zero. A prolonged SQL outage can
leave multiple completed transfers awaiting repair. Reconcile before Kafka
retention expires. Later journals may be recorded before a repaired event.

### Local recovery

1. Inspect the DLT in Kafbat and the Ledger log. Identify the transfer and
   event IDs, check the original outbox payload and correct the cause first.
   Do not post another payment or blindly replay malformed records.
2. In PowerShell set `$transferId` and `$eventId` to the reviewed UUIDs.
   Preview the matched local outbox row, then explicitly publish if appropriate.

   ```powershell
   .\scripts\replay-ledger.ps1 -TransferId $transferId -EventId $eventId
   .\scripts\replay-ledger.ps1 -TransferId $transferId -EventId $eventId -Publish
   ```

   The script targets the Windows Docker Desktop lab and requires both databases
   on mssql-local. It checks the completed, published outbox record and skips
   existing journals. It republishes to the original topic for **all** subscribers.
   It leaves the DLT intact. Do not run concurrent replays.

In SSMS verify one row per transfer with equal amounts on both sides.

```sql
USE ledger_db;
SELECT j.transfer_id, j.correlation_id, j.currency,
       d.account_id AS source_account, d.amount AS debit,
       c.account_id AS target_account, c.amount AS credit
FROM dbo.ledger_journals j
LEFT JOIN dbo.ledger_entries d ON d.journal_id=j.id AND d.entry_type='DEBIT'
LEFT JOIN dbo.ledger_entries c ON c.journal_id=j.id AND c.entry_type='CREDIT'
ORDER BY j.created_at DESC;
```

## Notification consumer

Phase 5.5.3 uses the same Kafka settings under [Enable locally](#enable-locally).
The Windows launcher passes only those two Kafka properties from
`transaction.env` to Notification. For an individual run, set the two
environment variables on the Notification process as well. Kafka is disabled
by default. Transaction Service owns both topics.

| Group | Topics | Initial position when no valid offset exists |
| --- | --- | --- |
| `nexabank-ledger-v1` | Completed | Earliest retained record |
| `nexabank-notification-v1` | Completed and failed | End of each partition |

With `latest`, records published before the first assignment can be skipped.
Wait for all six partition positions before testing. Subsequent starts resume
at committed offsets while they remain valid. Previously observed records are not backfilled.

Notification validates the topic, transfer key and v1 payload. A completed
transfer queues a PENDING EMAIL for each account. A failed transfer queues
one for the source only. No provider is called. One database transaction
covers all recipients before the listener returns and Kafka commits progress.
Replay skips existing (event, account, channel) keys, preserving delivery status.
See [Notification recovery](#notification-recovery) for failure handling.

1. Start the updated stack. Check both groups from a second terminal.

   ```powershell
   .\scripts\ledger-group.ps1
   .\scripts\notification-group.ps1
   ```

2. Send a new successful local test transfer. On its completed partition,
   both groups should advance past the same record. A business failure on
   the failed topic should advance only Notification. Use the record's topic,
   partition and offset to find it in `build/local-logs/notification-service.log`.
3. Run `.\scripts\stop-service.ps1 notification-service`. Send another
   completed test transfer. Ledger should catch up while Notification lags.
4. Run `.\scripts\start-service.ps1 notification-service`. Check both
   groups again after Kafka detects the membership change. Notification
   should catch up without another transfer. Check the two pending rows using the original transfer ID.

```sql
SELECT transfer_id, event_type, recipient_account_id, channel, status, occurred_at
FROM notification_db.dbo.notifications
WHERE transfer_id = '<transfer UUID from Postman>';
```

## Notification recovery

Phase 5.5.4 isolates Notification failures from Ledger. A valid
`TransferFailed` is a normal business outcome and queues a sender email.
A dead letter means Notification could not process a record.

| Source | Notification dead-letter topic (DLT) |
| --- | --- |
| `nexabank.transfers.completed` | `nexabank.notification.transfers.completed.dlt` |
| `nexabank.transfers.failed` | `nexabank.notification.transfers.failed.dlt` |

Invalid JSON, invalid v1 events and data integrity failures go directly to
the corresponding DLT. Other failures get three blocking retries after
1, 2 and 4 seconds. A restart can reset the count. Both recipient inserts
roll back together. Recovery waits for the broker to acknowledge the DLT
write before advancing the source offset. An unavailable DLT can stall
processing. A crash before the offset commit can duplicate a dead letter.
Monitor both DLTs even when group lag is zero.

1. In Kafbat, inspect the original key and value and the headers
   `source-topic`, `source-partition`, `source-offset` and `failure-class`.
   Match the source coordinates with the Notification log. Each DLT has
   three partitions in the lab and preserves the source partition number.
2. Fix the cause first. For a valid transfer, set `$transferId` and
   `$eventId` from the reviewed dead letter. Preview the original outbox
   record in the local lab. The script rejects existing email rows.
   Missing rows alone do not establish a DLT failure. Older events from
   the observation-only phase may also have no rows.

   ```powershell
   .\scripts\replay-notification.ps1 -TransferId $transferId -EventId $eventId
   ```

3. After checking the preview, append `-Publish` once. This republishes the
   original outbox event to all source subscribers, including Ledger for
   completed transfers. It leaves the DLT intact. Never submit a new payment
   to fix a missing notification. Investigate malformed records separately.
4. Verify the source group caught up, check the log for the new offset and
   query the rows by transfer ID. Expect two emails for completion or one
   for failure. Check for new dead letters before repeating any repair.

## Ledger scaling

Enable Kafka as above. Restart the updated launcher once with
`.\scripts\start-local.ps1`. For three JVMs immediately use
`.\scripts\start-local.ps1 -LedgerInstances 3`. Each runs the same JAR with
one listener and the same group `nexabank-ledger-v1` and database `ledger_db`.
The client ID includes the server port. Logs in `build/local-logs` use the
instance name. No extra databases or topic partitions are required.

In a second PowerShell terminal, run one command at a time. Run
`.\scripts\ledger-group.ps1` between changes to inspect membership and lag.
Wait for Kafka to assign partitions after each change. Application health
can report UP before the consumer joins.

```powershell
.\scripts\ledger-group.ps1
.\scripts\start-service.ps1 ledger-service-2
.\scripts\start-service.ps1 ledger-service-3
.\scripts\start-service.ps1 ledger-service-4
```

| Ledger JVMs | Ports | Expected partition counts in any order |
| --- | --- | --- |
| 1 | 8084 | 3 |
| 2 | 8084–8085 | 2, 1 |
| 3 | 8084–8086 | 1, 1, 1 |
| 4 | 8084–8087 | 1, 1, 1, 0 |

The member with zero partitions may be any instance. Pick an **active**
member from the first table and stop it using its name, for example
`.\scripts\stop-service.ps1 ledger-service-2` for port 8085. The launcher
terminates the process, so allow time for Kafka to detect its absence.
Recheck until three survivors own one partition each. Verify the departed
member's partition has a new owner. The two tables are separate snapshots.
No payment is needed to observe reassignment. Return to the default by
starting `ledger-service` and stopping replicas 2, 3 and 4.

Only three consumers can process this three-partition topic concurrently.
A busy partition still has one owner. Ordering is per partition and the
transfer key does not guarantee ordering by account. Redelivery can happen
around reassignment, so all instances share the same unique journal IDs
for events and transfers.

## Automated verification

With the prerequisites in the [integration guide](../integration-tests/README.md) and the local apache/kafka:4.1.1 image, run the following in PowerShell.

```powershell
.\gradlew.bat test e2eTest -PwithKafka
```

This uses a temporary broker and disposable SQL Server. It exercises transient
recovery, malformed JSON, retry exhaustion, rollback and same-partition replay.
The standard e2eTest verifies the outbox without requiring Kafka.
