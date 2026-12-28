# Phase 5.1 — Kafka fundamentals

Start Docker Desktop with Linux containers, then run this from the repository root in PowerShell.

```powershell
.\scripts\kafka-lab.ps1
```

The first run downloads Apache Kafka and Kafbat UI. No Java services, databases or Keycloak login are required. The script starts a separate Compose project, creates a three-partition topic with a unique suffix, sends one synthetic event and checks that two console consumers in different groups both receive it. The group names represent future consumers. No banking code runs.

## Follow one event

1. Open [Kafbat UI](http://127.0.0.1:8090) and select the topic printed by the script.
2. Inspect the three partitions. Only one should have the record. Kafka uses the transfer ID key to select a partition with the default keyed partitioner.
3. Compare the partition, offset and key in both console outputs. They describe one stored record. A group tracks its own next offset per partition. An offset alone cannot identify an event across partitions.
4. Imagine a second ledger worker joining the same group. Kafka assigns partitions across the workers. With three partitions, a fourth worker in that group would have no partition assigned. A notification worker in another group can independently read every partition.
5. A consumer can crash after writing an entry and before committing its offset. On restart the record may be delivered again. A future ledger should deduplicate by event ID in the same database transaction as its entries.

## Local architecture

The single Kafka process acts as broker (stores records and serves clients) and KRaft controller (manages cluster metadata). Replication factor one means there is no standby copy. A real multi-broker cluster can replicate partitions across brokers. Each partition has a leader handling writes. Order is local to a partition. A transfer ID key groups events for one transfer and provides no ordering across different transfers on the same account.

Host clients connect to `127.0.0.1:9092`. Containers use `kafka:29092`. The listeners use plaintext without authentication for a local exercise only. Keep all records synthetic. The UI is read-only.

Stop the lab with the following command.

```powershell
docker compose -f docker-compose.kafka.yml down
```

The named volume survives shutdown. Records age out under a 24-hour retention policy as segments become eligible for cleanup. Topic names remain. Each run creates a new topic.

## Next step

Phase 5.2 will connect a Spring Kafka producer. Before enabling ledger writes, address the failure window between the database commit and Kafka publication. A transactional outbox stores the event with the business update so a publisher can retry.

See the [Apache Kafka introduction](https://kafka.apache.org/41/getting-started/introduction/) and [quickstart](https://kafka.apache.org/41/getting-started/quickstart/).
