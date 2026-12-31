package com.nexabank.e2e;

import java.net.URI;
import java.net.http.*;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import org.junit.jupiter.api.*;
import org.apache.kafka.clients.consumer.KafkaConsumer;
import org.apache.kafka.clients.admin.Admin;
import org.apache.kafka.clients.producer.KafkaProducer;
import org.apache.kafka.clients.producer.ProducerRecord;
import org.apache.kafka.common.TopicPartition;
import org.apache.kafka.common.serialization.StringSerializer;
import org.apache.kafka.common.serialization.StringDeserializer;
import tools.jackson.databind.*;
import static org.junit.jupiter.api.Assertions.*;

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class BankingWorkflowTest {
    private final ObjectMapper json = new ObjectMapper();
    private BankStack bank;
    private String asha, ram, teller, officer, manager;
    private static final String POSTING = "/internal/v1/accounts/transfers";
    private static final String NOTIFICATIONS = "nexabank-notification-v1";

    @BeforeAll void start() throws Exception {
        bank = new BankStack();
        bank.start();
        if (bank.bootstrap != null) {
            // With latest, wait for the initial positions before producing any transfers.
            try (var admin = Admin.create(Map.of("bootstrap.servers", bank.bootstrap))) {
                var initial = new HashMap<TopicPartition,Long>();
                for (String topic : List.of("nexabank.transfers.completed", "nexabank.transfers.failed")) {
                    for (int p = 0; p < 3; p++) initial.put(new TopicPartition(topic, p), 0L);
                }
                awaitOffsets(admin, NOTIFICATIONS, initial);
            }
        }
        asha = user("asha", "CUSTOMER");
        ram = user("ram", "CUSTOMER");
        teller = user("ravi", "BANK_TELLER");
        officer = user("priya", "KYC_OFFICER");
        manager = user("anjali", "BANK_MANAGER");
    }

    @AfterAll void stop() throws Exception { if (bank != null) bank.close(); }

    @Test void notificationSchemaAllowsOneDeliveryPerEventAccountAndChannel() throws Exception {
        try (var db = bank.connect("notification_db")) {
            db.setAutoCommit(false);
            try (var insert = db.prepareStatement("""
                    INSERT INTO dbo.notifications
                        (id,event_id,event_type,event_version,transfer_id,correlation_id,recipient_account_id,channel,occurred_at)
                    VALUES (NEWID(),?,'TransferCompleted',1,?,'notification-test',?,?,SYSUTCDATETIME())
                    """)) {
                insert.setString(1, UUID.randomUUID().toString());
                insert.setString(2, UUID.randomUUID().toString());
                insert.setString(3, UUID.randomUUID().toString());
                insert.setString(4, "EMAIL");
                assertEquals(1, insert.executeUpdate());
                insert.setString(4, "SMS");
                assertEquals(1, insert.executeUpdate());
                insert.setString(3, UUID.randomUUID().toString());
                assertEquals(1, insert.executeUpdate());
                try (var sql = db.createStatement();
                     var rows = sql.executeQuery("SELECT COUNT(*) FROM dbo.notifications WHERE status='PENDING' AND correlation_id='notification-test'")) {
                    assertTrue(rows.next());
                    assertEquals(3, rows.getInt(1));
                }
                var duplicate = assertThrows(java.sql.SQLException.class, insert::executeUpdate);
                assertEquals(2627, duplicate.getErrorCode());
            } finally {
                db.rollback();
            }
        }
    }

    @Test void ledgerSchemaEnforcesUniqueReferencesAndAppendOnlyEntries() throws Exception {
        try (var db = bank.connect("ledger_db"); var sql = db.createStatement()) {
            String journal = """
                    INSERT INTO dbo.ledger_journals (id,event_id,transfer_id,event_type,event_version,
                        currency,correlation_id,occurred_at)
                    VALUES (NEWID(),NEWID(),NEWID(),'TransferCompleted',1,'INR','test',SYSDATETIMEOFFSET())
                    """;
            assertEquals(1, sql.executeUpdate(journal));
            for (String reference : List.of("event_id", "transfer_id")) {
                String duplicate = "INSERT INTO dbo.ledger_journals (id,event_id,transfer_id,event_type,"
                        + "event_version,currency,correlation_id,occurred_at) SELECT NEWID(),"
                        + (reference.equals("event_id") ? "event_id,NEWID()" : "NEWID(),transfer_id")
                        + ",event_type,event_version,currency,correlation_id,occurred_at FROM dbo.ledger_journals";
                assertEquals(2627, assertThrows(java.sql.SQLException.class, () -> sql.executeUpdate(duplicate)).getErrorCode());
            }
            String entry = """
                    INSERT INTO dbo.ledger_entries (id,journal_id,account_id,entry_type,amount)
                    SELECT NEWID(),id,NEWID(),'%s',%d FROM dbo.ledger_journals WHERE correlation_id='test'
                    """;
            assertEquals(547, assertThrows(java.sql.SQLException.class,
                    () -> sql.executeUpdate(entry.formatted("DEBIT", 0))).getErrorCode());
            assertEquals(1, sql.executeUpdate(entry.formatted("DEBIT", 500)));
            assertEquals(1, sql.executeUpdate(entry.formatted("CREDIT", 500)));
            assertEquals(2627, assertThrows(java.sql.SQLException.class,
                    () -> sql.executeUpdate(entry.formatted("DEBIT", 500))).getErrorCode());
            assertEquals(51002, assertThrows(java.sql.SQLException.class,
                    () -> sql.executeUpdate("DELETE FROM dbo.ledger_entries")).getErrorCode());
            assertEquals(51001, assertThrows(java.sql.SQLException.class,
                    () -> sql.executeUpdate("UPDATE dbo.ledger_journals SET currency='USD'")).getErrorCode());
            try (var rows = sql.executeQuery("SELECT COUNT(*) FROM dbo.ledger_entries e JOIN dbo.ledger_journals j ON j.id=e.journal_id WHERE j.correlation_id='test'")) {
                assertTrue(rows.next());
                assertEquals(2, rows.getInt(1));
            }
        }
    }

    private String user(String name, String role) {
        return bank.auth.jwt(name, "nexabank-api", "postman", role);
    }

    private JsonNode call(String token, String method, String path, Object body, int status) throws Exception {
        return send(token, method, path, body, null, status);
    }

    private JsonNode send(String token, String method, String path, Object body, String key, int... statuses)
            throws Exception {
        String trace = UUID.randomUUID().toString();
        var builder = HttpRequest.newBuilder(URI.create((path.equals(POSTING) ? bank.accounts() : bank.api()) + path))
                .timeout(Duration.ofSeconds(45)).header("Content-Type", "application/json")
                .header("X-Correlation-ID", trace);
        if (token != null) builder.header("Authorization", "Bearer " + token);
        if (key != null) builder.header("Idempotency-Key", key);
        var request = builder.method(method, body == null ? HttpRequest.BodyPublishers.noBody()
                : HttpRequest.BodyPublishers.ofString(json.writeValueAsString(body))).build();
        var response = bank.http.send(request, HttpResponse.BodyHandlers.ofString());
        assertTrue(Arrays.stream(statuses).anyMatch(s -> s == response.statusCode()),
                () -> method + " " + path + " expected " + Arrays.toString(statuses) + " got "
                        + response.statusCode() + " " + response.body() + " trace " + trace);
        if (response.statusCode() < 300)
            assertEquals(trace, response.headers().firstValue("X-Correlation-ID").orElse(""));
        return json.readTree(response.body());
    }

    @Test void separatesStaffAndServicePermissions() throws Exception {
        call(null, "GET", "/customers/me", null, 401);
        call(teller, "GET", "/customers/me", null, 403);
        call(manager, "POST", "/transfers", Map.of(), 403);
        call(asha, "POST", POSTING, Map.of(), 401);
        call(bank.auth.jwt("svc", "account-posting", "other", ""), "POST", POSTING, Map.of(), 403);
    }

    private String register(String token, String name) throws Exception {
        var profile = new HashMap<String,String>(Map.of("firstName", name, "lastName", "Test",
                "email", name + "@example.com", "dateOfBirth", "1995-08-15"));
        String id = call(token, "POST", "/customers", profile, 201).get("id").asString();
        profile.put("email", name + "2@example.com");
        call(token, "POST", "/customers", profile, 409);
        assertEquals(id, call(token, "GET", "/customers/me", null, 200).get("customerId").asString());
        return id;
    }

    private String open(String token, String id) throws Exception {
        var request = Map.of("customerId", id, "accountType", "SAVINGS", "currency", "INR");
        call(token, "POST", "/accounts", request, 422);
        var decision = Map.of("status", "VERIFIED", "reason", "Test verification");
        String kyc = "/customers/" + id + "/kyc";
        call(teller, "PATCH", kyc, decision, 403);
        call(officer, "PATCH", kyc, decision, 200);
        return call(token, "POST", "/accounts", request, 201).get("id").asString();
    }

    private JsonNode transfer(String token, String key, String from, String to, int amount, int... statuses)
            throws Exception {
        return send(token, "POST", "/transfers", Map.of("sourceAccountId", from, "targetAccountId", to,
                "amount", amount, "currency", "INR"), key, statuses);
    }

    private void balance(String token, String id, int expected) throws Exception {
        var value = call(token, "GET", "/accounts/" + id, null, 200).get("balance").decimalValue();
        assertEquals(expected, value.intValueExact());
    }

    @Test void verifiesOwnershipAndExactlyOncePosting() throws Exception {
        String owner = register(asha, "Asha");
        String other = register(ram, "Ram");
        call(ram, "GET", "/customers/" + owner, null, 404);
        String a = open(asha, owner);
        String b = open(ram, other);
        call(ram, "GET", "/accounts/" + a, null, 404);
        call(ram, "GET", "/accounts?customerId=" + owner, null, 404);
        call(ram, "POST", "/accounts", Map.of("customerId", owner, "accountType", "SAVINGS", "currency", "INR"), 403);
        String deposits = "/accounts/" + a + "/deposits";
        call(asha, "POST", deposits, Map.of("amount", 1000), 403);
        call(teller, "POST", deposits, Map.of("amount", 1000), 200);
        transfer(ram, "unauthorized", a, b, 100, 404);

        if (bank.bootstrap != null) {
            try (var db = bank.connect("ledger_db"); var sql = db.createStatement()) {
                // Sequence values survive rollback. Fail exactly the first credit insert.
                sql.execute("CREATE SEQUENCE credit_attempt START WITH 1 INCREMENT BY 1");
                sql.execute("""
                        CREATE TRIGGER fail_first_credit ON ledger_entries AFTER INSERT AS
                        BEGIN
                            IF EXISTS (SELECT 1 FROM inserted WHERE entry_type='CREDIT')
                            BEGIN
                                DECLARE @attempt BIGINT = NEXT VALUE FOR credit_attempt;
                                IF @attempt = 1 THROW 51003, 'Simulated credit failure', 1;
                            END
                        END
                        """);
            }
        }
        bank.auth.delayNextGrant();
        var failure = transfer(asha, "shared", a, b, 250, 503);
        assertTrue(failure.get("detail").asString().contains("PENDING"));
        balance(asha, a, 1000);
        balance(ram, b, 0);
        var recovered = transfer(asha, "shared", a, b, 250, 200);
        String id = recovered.get("id").asString();
        assertTrue(failure.get("detail").asString().contains(id));
        assertEquals("COMPLETED", recovered.get("status").asString());
        call(asha, "GET", "/transfers/" + id, null, 200);
        call(ram, "GET", "/transfers/" + id, null, 404);
        transfer(asha, "shared", a, b, 251, 422);
        var reverse = transfer(ram, "shared", b, a, 50, 201);
        assertNotEquals(id, reverse.get("id").asString());
        assertEquals("COMPLETED", reverse.get("status").asString());

        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var gate = new CyclicBarrier(3);
            List<Future<JsonNode>> attempts = new ArrayList<>();
            for (int i = 0; i < 3; i++) attempts.add(pool.submit(() -> {
                gate.await(10, TimeUnit.SECONDS);
                return transfer(asha, "race", a, b, 100, 200, 201, 503);
            }));
            for (var attempt : attempts) attempt.get();
            var replay = transfer(asha, "race", a, b, 100, 200);
            assertEquals("COMPLETED", replay.get("status").asString());
            for (var attempt : attempts) {
                var result = attempt.get();
                if (result.has("id")) assertEquals(replay.get("id"), result.get("id"));
                else assertTrue(result.get("detail").asString().contains(replay.get("id").asString()));
            }
        }
        call(manager, "POST", "/accounts/" + b + "/freeze", null, 200);
        assertEquals("FAILED", transfer(asha, "frozen", a, b, 10, 201).get("status").asString());
        balance(asha, a, 700);
        balance(ram, b, 300);
        try (var db = bank.connect("transaction_db"); var sql = db.createStatement();
             var rows = sql.executeQuery("SELECT COUNT(*), COUNT(initiating_customer_id), "
                     + "(SELECT COUNT(*) FROM account_db.dbo.processed_transfers) FROM transfers")) {
            assertTrue(rows.next());
            assertEquals(4, rows.getInt(1));
            assertEquals(4, rows.getInt(2));
            assertEquals(3, rows.getInt(3));
        }
        verifyEvents();
    }

    private void verifyEvents() throws Exception {
        Map<String, JsonNode> expected = new HashMap<>();
        try (var db = bank.connect("transaction_db"); var sql = db.createStatement();
             var rows = sql.executeQuery("""
                     SELECT t.id, t.status, o.payload FROM transfers t
                     JOIN transfer_outbox o ON t.id = o.transfer_id
                     """)) {
            while (rows.next()) {
                String id = rows.getString(1).toLowerCase(Locale.ROOT);
                var event = json.readTree(rows.getString(3));
                assertEquals(id, event.get("transferId").asString());
                assertEquals("COMPLETED".equals(rows.getString(2)) ? "TransferCompleted" : "TransferFailed",
                        event.get("eventType").asString());
                assertEquals(1, event.get("eventVersion").asInt());
                UUID.fromString(event.get("eventId").asString());
                UUID.fromString(event.get("correlationId").asString());
                assertFalse(event.has("idempotencyKey"));
                expected.put(id, event);
            }
        }
        assertEquals(4, expected.size());
        if (bank.bootstrap == null) return;
        var originals = new HashMap<TopicPartition,Long>();
        try (var consumer = new KafkaConsumer<String, String>(Map.of(
                "bootstrap.servers", bank.bootstrap, "group.id", "verify-events",
                "auto.offset.reset", "earliest", "enable.auto.commit", false),
                new StringDeserializer(), new StringDeserializer())) {
            consumer.subscribe(List.of("nexabank.transfers.completed", "nexabank.transfers.failed"));
            long deadline = System.nanoTime() + Duration.ofSeconds(45).toNanos();
            Set<String> received = new HashSet<>();
            while (received.size() < expected.size() && System.nanoTime() < deadline) {
                for (var record : consumer.poll(Duration.ofSeconds(1))) {
                    var event = json.readTree(record.value());
                    assertEquals(expected.get(record.key()), event);
                    assertEquals(event.get("eventType").asString().equals("TransferCompleted")
                            ? "nexabank.transfers.completed" : "nexabank.transfers.failed", record.topic());
                    received.add(record.key());
                    originals.put(new TopicPartition(record.topic(), record.partition()), record.offset() + 1);
                }
            }
            assertEquals(expected.keySet(), received);
        }
        try (var admin = Admin.create(Map.of("bootstrap.servers", bank.bootstrap))) {
            awaitOffsets(admin, NOTIFICATIONS, originals);
        }
        verifyNotifications(expected);
        verifyLedger(expected);
    }

    private void awaitOffsets(Admin admin, String group, Map<TopicPartition,Long> required) throws Exception {
        long deadline = System.nanoTime() + Duration.ofSeconds(120).toNanos();
        while (true) {
            var offsets = admin.listConsumerGroupOffsets(group)
                    .partitionsToOffsetAndMetadata().get(10, TimeUnit.SECONDS);
            if (required.entrySet().stream().allMatch(e -> offsets.get(e.getKey()) != null
                    && offsets.get(e.getKey()).offset() >= e.getValue())) return;
            assertTrue(System.nanoTime() < deadline, group + " expected " + required + " observed " + offsets);
            Thread.sleep(500);
        }
    }

    private void verifyNotifications(Map<String, JsonNode> events) throws Exception {
        var expected = new HashSet<String>();
        for (var event : events.values()) {
            String prefix = event.get("eventId").asString() + "/" + event.get("transferId").asString() + "/";
            expected.add(prefix + event.get("sourceAccountId").asString());
            if ("TransferCompleted".equals(event.get("eventType").asString())) {
                expected.add(prefix + event.get("targetAccountId").asString());
            }
        }
        try (var db = bank.connect("notification_db"); var sql = db.createStatement();
             var rows = sql.executeQuery("SELECT * FROM dbo.notifications")) {
            while (rows.next()) {
                String transfer = rows.getString("transfer_id").toLowerCase(Locale.ROOT);
                String key = rows.getString("event_id") + "/" + transfer + "/" + rows.getString("recipient_account_id");
                assertTrue(expected.remove(key.toLowerCase(Locale.ROOT)), key);
                assertEquals("EMAIL", rows.getString("channel"));
                assertEquals("PENDING", rows.getString("status"));
                assertEquals(events.get(transfer).get("correlationId").asString(), rows.getString("correlation_id"));
                assertEquals(events.get(transfer).get("eventType").asString(), rows.getString("event_type"));
            }
        }
        assertTrue(expected.isEmpty(), expected.toString());
    }

    private void verifyLedger(Map<String, JsonNode> events) throws Exception {
        var config = Map.<String,Object>of("bootstrap.servers", bank.bootstrap);
        String topic = "nexabank.transfers.completed";
        try (var producer = new KafkaProducer<String,String>(config, new StringSerializer(), new StringSerializer());
             var admin = Admin.create(config);
             var db = bank.connect("ledger_db"); var sql = db.createStatement()) {
            var required = new HashMap<TopicPartition,Long>();
            bank.stopNotification();
            var before = admin.listConsumerGroupOffsets(NOTIFICATIONS)
                    .partitionsToOffsetAndMetadata().get(10, TimeUnit.SECONDS);
            for (var item : events.entrySet()) {
                if (!item.getValue().get("eventType").asString().equals("TransferCompleted")) continue;
                var sent = producer.send(new ProducerRecord<>(topic, item.getKey(), item.getValue().toString()))
                        .get(10, TimeUnit.SECONDS);
                required.put(new TopicPartition(topic, sent.partition()), sent.offset() + 1);
            }
            // Ledger can commit replays while Notification is offline.
            assertFalse(required.isEmpty());
            awaitOffsets(admin, "nexabank-ledger-v1", required);
            assertEquals(before, admin.listConsumerGroupOffsets(NOTIFICATIONS)
                    .partitionsToOffsetAndMetadata().get(10, TimeUnit.SECONDS));
            required.forEach((partition, next) -> assertTrue(before.get(partition).offset() < next));
            bank.restartNotification();
            awaitOffsets(admin, NOTIFICATIONS, required);
            verifyNotifications(events);
            try (var rows = sql.executeQuery("""
                    SELECT t.status,j.event_id,j.correlation_id,j.currency,d.amount,c.amount,
                           t.amount,d.account_id,c.account_id,t.source_account_id,t.target_account_id,t.id
                    FROM transaction_db.dbo.transfers t
                    LEFT JOIN ledger_journals j ON j.transfer_id=t.id
                    LEFT JOIN ledger_entries d ON d.journal_id=j.id AND d.entry_type='DEBIT'
                    LEFT JOIN ledger_entries c ON c.journal_id=j.id AND c.entry_type='CREDIT'
                    """)) {
                int posted = 0;
                while (rows.next()) {
                    if ("FAILED".equals(rows.getString(1))) {
                        assertNull(rows.getString(2));
                        continue;
                    }
                    var event = events.get(rows.getString(12).toLowerCase(Locale.ROOT));
                    assertEquals(event.get("eventId").asString(), rows.getString(2).toLowerCase(Locale.ROOT));
                    assertEquals(event.get("correlationId").asString(), rows.getString(3));
                    assertEquals("INR", rows.getString(4));
                    assertEquals(rows.getBigDecimal(7), rows.getBigDecimal(5));
                    assertEquals(rows.getBigDecimal(7), rows.getBigDecimal(6));
                    assertEquals(rows.getString(10), rows.getString(8));
                    assertEquals(rows.getString(11), rows.getString(9));
                    posted++;
                }
                assertEquals(3, posted);
            }
            sql.execute("DROP TRIGGER fail_first_credit");
            verifyDeadLetters(producer, sql, topic);
            verifyNotificationRecovery(producer, admin);
        }
    }

    private void verifyNotificationRecovery(KafkaProducer<String,String> producer, Admin admin) throws Exception {
        String topic = "nexabank.transfers.completed";
        String failed = "nexabank.transfers.failed";
        String id = UUID.randomUUID().toString();
        String recipient = UUID.randomUUID().toString();
        String payload = """
                {"eventId":"%s","transferId":"%s","eventVersion":1,"eventType":"TransferCompleted",
                 "sourceAccountId":"%s","targetAccountId":"%s","correlationId":"notification-recovery",
                 "amount":25.00,"currency":"INR","occurredAt":"2026-01-01T00:00:00Z"}
                """.formatted(UUID.randomUUID(), id, UUID.randomUUID(), recipient);
        try (var db = bank.connect("notification_db"); var sql = db.createStatement();
             var reader = new KafkaConsumer<String,String>(Map.of("bootstrap.servers", bank.bootstrap,
                     "enable.auto.commit", false), new StringDeserializer(), new StringDeserializer())) {
            // Fail the second recipient to prove that the first insert also rolls back.
            sql.execute("CREATE SEQUENCE notification_attempt AS INT START WITH 1 INCREMENT BY 1");
            sql.execute("""
                    CREATE TRIGGER fail_notification ON dbo.notifications AFTER INSERT AS
                    BEGIN
                        IF EXISTS (SELECT 1 FROM inserted WHERE recipient_account_id='%s')
                        BEGIN
                            DECLARE @attempt INT = NEXT VALUE FOR notification_attempt;
                            THROW 51005, 'Forced notification failure', 1;
                        END
                    END
                    """.formatted(recipient));
            var invalid = producer.send(new ProducerRecord<>(failed, 1, id, "{bad")).get(10, TimeUnit.SECONDS);
            var exhausted = producer.send(new ProducerRecord<>(topic, 1, id, payload)).get(10, TimeUnit.SECONDS);
            var expected = new HashMap<TopicPartition,org.apache.kafka.clients.producer.RecordMetadata>();
            expected.put(new TopicPartition("nexabank.notification.transfers.failed.dlt", 1), invalid);
            expected.put(new TopicPartition("nexabank.notification.transfers.completed.dlt", 1), exhausted);
            reader.assign(List.copyOf(expected.keySet()));
            reader.seekToBeginning(reader.assignment());
            long deadline = System.nanoTime() + Duration.ofSeconds(50).toNanos();
            while (!expected.isEmpty() && System.nanoTime() < deadline) {
                for (var letter : reader.poll(Duration.ofSeconds(1))) {
                    var source = expected.remove(new TopicPartition(letter.topic(), letter.partition()));
                    assertNotNull(source);
                    assertEquals(id, letter.key());
                    assertEquals(source == invalid ? "{bad" : payload, letter.value());
                    var headers = new HashMap<String,String>();
                    letter.headers().forEach(h -> headers.put(h.key(),
                            new String(h.value(), java.nio.charset.StandardCharsets.UTF_8)));
                    assertEquals(source.topic(), headers.get("source-topic"));
                    assertEquals("1", headers.get("source-partition"));
                    assertEquals(Long.toString(source.offset()), headers.get("source-offset"));
                    assertNotNull(headers.get("failure-class"));
                }
            }
            assertTrue(expected.isEmpty(), "Missing notification dead letters");
            var partition = new TopicPartition(topic, 1);
            awaitOffsets(admin, NOTIFICATIONS, Map.of(partition, exhausted.offset()+1,
                    new TopicPartition(failed, 1), invalid.offset()+1));
            String count = "SELECT COUNT(*) FROM dbo.notifications WHERE correlation_id='notification-recovery'";
            try (var rows = sql.executeQuery("SELECT CONVERT(int,current_value), (" + count
                    + ") FROM sys.sequences WHERE name='notification_attempt'")) {
                assertTrue(rows.next());
                assertEquals(4, rows.getInt(1));
                assertEquals(0, rows.getInt(2));
            }
            sql.execute("DROP TRIGGER fail_notification");
            for (int i = 0; i < 2; i++) {
                var replay = producer.send(new ProducerRecord<>(topic, 1, id, payload)).get(10, TimeUnit.SECONDS);
                awaitOffsets(admin, NOTIFICATIONS, Map.of(partition, replay.offset()+1));
                try (var rows = sql.executeQuery(count)) {
                    assertTrue(rows.next());
                    assertEquals(2, rows.getInt(1));
                }
            }
        }
    }

    private void verifyDeadLetters(KafkaProducer<String,String> producer, java.sql.Statement sql,
                                   String topic) throws Exception {
        // Only the disposable broker and database receive these synthetic events.
        String id = UUID.randomUUID().toString();
        String payload = """
                {"eventId":"%s","transferId":"%s","eventVersion":1,"eventType":"TransferCompleted",
                 "sourceAccountId":"%s","targetAccountId":"%s","correlationId":"retry-test",
                 "amount":25.00,"currency":"INR","occurredAt":"2026-01-01T00:00:00Z"}
                """.formatted(UUID.randomUUID(), id, UUID.randomUUID(), UUID.randomUUID());
        sql.execute("CREATE SEQUENCE retry_count AS INT START WITH 1 INCREMENT BY 1");
        sql.execute("""
                CREATE TRIGGER fail_posting ON ledger_entries AFTER INSERT AS
                BEGIN
                    DECLARE @attempt INT = NEXT VALUE FOR retry_count;
                    THROW 51004, 'Forced posting failure', 1;
                END
                """);
        var broken = producer.send(new ProducerRecord<>(topic, 0, id, "{bad")).get(10, TimeUnit.SECONDS);
        var valid = producer.send(new ProducerRecord<>(topic, 0, id, payload)).get(10, TimeUnit.SECONDS);
        String dlt = "nexabank.ledger.transfers.completed.dlt";
        try (var reader = new KafkaConsumer<String,String>(Map.of("bootstrap.servers", bank.bootstrap,
                "enable.auto.commit", false), new StringDeserializer(), new StringDeserializer())) {
            reader.assign(List.of(new TopicPartition(dlt, 0)));
            reader.seekToBeginning(reader.assignment());
            var expected = new ArrayDeque<>(List.of(broken, valid));
            long deadline = System.nanoTime() + Duration.ofSeconds(50).toNanos();
            while (!expected.isEmpty() && System.nanoTime() < deadline) {
                for (var record : reader.poll(Duration.ofSeconds(1))) {
                    var source = expected.remove();
                    assertEquals(id, record.key());
                    assertEquals(source == broken ? "{bad" : payload, record.value());
                    assertArrayEquals(Long.toString(source.offset()).getBytes(java.nio.charset.StandardCharsets.UTF_8),
                            record.headers().lastHeader("source-offset").value());
                    assertNotNull(record.headers().lastHeader("failure-class"));
                }
            }
            assertTrue(expected.isEmpty(), "Missing dead letters");
        }
        try (var rows = sql.executeQuery("""
                SELECT CONVERT(int,current_value), (SELECT COUNT(*) FROM ledger_journals WHERE correlation_id='retry-test')
                FROM sys.sequences WHERE name='retry_count'
                """)) {
            assertTrue(rows.next());
            assertEquals(4, rows.getInt(1));
            assertEquals(0, rows.getInt(2));
        }
        sql.execute("DROP TRIGGER fail_posting");
        producer.send(new ProducerRecord<>(topic, 0, id, payload)).get(10, TimeUnit.SECONDS);
        for (int i = 0; i < 60; i++) {
            try (var rows = sql.executeQuery("""
                    SELECT COUNT(*) FROM ledger_journals j JOIN ledger_entries e ON e.journal_id=j.id
                    WHERE j.correlation_id='retry-test'
                    """)) {
                if (rows.next() && rows.getInt(1) == 2) return;
            }
            Thread.sleep(500);
        }
        fail("Same-partition replay did not post after recovery");
    }
}
