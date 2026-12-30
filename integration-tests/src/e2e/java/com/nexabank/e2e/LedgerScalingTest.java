package com.nexabank.e2e;

import java.time.Duration;
import java.util.*;
import java.util.concurrent.TimeUnit;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.admin.MemberDescription;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.GroupState;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfSystemProperty;
import static org.junit.jupiter.api.Assertions.*;

@EnabledIfSystemProperty(named = "withLedgerScaling", matches = "true")
class LedgerScalingTest {
    private static final String GROUP = "nexabank-ledger-v1";
    private static final String TOPIC = "nexabank.transfers.completed";

    @Test void redistributesPartitionsAfterOwnerExits() throws Exception {
        try (var bank = new BankStack()) {
            bank.start();
            var config = Map.<String,Object>of("bootstrap.servers", bank.bootstrap);
            try (var admin = Admin.create(config);
                 var producer = new KafkaProducer<String,String>(config, new StringSerializer(), new StringSerializer())) {
                awaitMembers(admin, 3);
                var replicas = new HashMap<String,Process>();
                for (int n = 2; n <= 4; n++) {
                    var process = bank.addLedger(n);
                    replicas.put(bank.ledgerClientPrefix(n), process);
                    if (n == 2) awaitMembers(admin, 1, 2);
                    if (n == 3) awaitMembers(admin, 1, 1, 1);
                }
                var members = awaitMembers(admin, 0, 1, 1, 1);
                var victim = members.stream().filter(m -> !m.assignment().topicPartitions().isEmpty())
                        .filter(m -> replicas.keySet().stream().anyMatch(prefix -> m.clientId().startsWith(prefix)))
                        .findFirst().orElseThrow();
                var partition = victim.assignment().topicPartitions().iterator().next();
                var process = replicas.entrySet().stream().filter(e -> victim.clientId().startsWith(e.getKey()))
                        .findFirst().orElseThrow().getValue();
                process.destroyForcibly().waitFor();
                // Queue the same event twice while its original owner is offline.
                String id = UUID.randomUUID().toString();
                String payload = """
                        {"eventId":"%s","eventType":"TransferCompleted","eventVersion":1,"transferId":"%s",
                         "sourceAccountId":"%s","targetAccountId":"%s","amount":100,"currency":"INR",
                         "correlationId":"scaling-test","occurredAt":"2026-01-01T00:00:00Z"}
                        """.formatted(UUID.randomUUID(), id, UUID.randomUUID(), UUID.randomUUID());
                var record = new ProducerRecord<>(TOPIC, partition.partition(), id, payload);
                producer.send(record).get(15, TimeUnit.SECONDS);
                long next = producer.send(record).get(15, TimeUnit.SECONDS).offset() + 1;
                var survivors = awaitMembers(admin, 1, 1, 1);
                assertTrue(survivors.stream().noneMatch(m -> m.clientId().equals(victim.clientId())));
                long deadline = System.nanoTime() + Duration.ofSeconds(60).toNanos();
                while (true) {
                    var offset = admin.listConsumerGroupOffsets(GROUP).partitionsToOffsetAndMetadata()
                            .get(10, TimeUnit.SECONDS).get(partition);
                    if (offset != null && offset.offset() >= next) break;
                    assertTrue(System.nanoTime() < deadline, "Replacement consumer did not catch up");
                    Thread.sleep(500);
                }
                try (var db = bank.connect("ledger_db"); var sql = db.createStatement();
                     var rows = sql.executeQuery("""
                             SELECT COUNT(DISTINCT j.id), COUNT(e.id), SUM(CASE WHEN e.entry_type='DEBIT'
                                THEN e.amount ELSE -e.amount END)
                             FROM ledger_journals j JOIN ledger_entries e ON j.id=e.journal_id
                             WHERE j.correlation_id='scaling-test'
                             """)) {
                    assertTrue(rows.next());
                    assertEquals(1, rows.getInt(1));
                    assertEquals(2, rows.getInt(2));
                    assertEquals(0, rows.getBigDecimal(3).signum());
                }
            }
        }
    }

    private Collection<MemberDescription> awaitMembers(Admin admin, int... counts) throws Exception {
        long deadline = System.nanoTime() + Duration.ofMinutes(3).toNanos();
        var expected = Set.of(new TopicPartition(TOPIC, 0), new TopicPartition(TOPIC, 1), new TopicPartition(TOPIC, 2));
        while (System.nanoTime() < deadline) {
            Thread.sleep(1000);
            var group = admin.describeConsumerGroups(List.of(GROUP)).all().get(15, TimeUnit.SECONDS).get(GROUP);
            if (group.groupState() != GroupState.STABLE) continue;
            var members = group.members();
            int[] actual = members.stream().mapToInt(m -> m.assignment().topicPartitions().size()).sorted().toArray();
            if (!Arrays.equals(actual, counts)) continue;
            var assigned = new HashSet<TopicPartition>();
            for (var member : members) assigned.addAll(member.assignment().topicPartitions());
            assertEquals(expected, assigned);
            assertEquals(counts.length, members.stream().map(MemberDescription::clientId).distinct().count());
            System.out.println("Stable partition counts " + Arrays.toString(actual));
            return members;
        }
        throw new AssertionError("Expected partition counts " + Arrays.toString(counts));
    }
}
