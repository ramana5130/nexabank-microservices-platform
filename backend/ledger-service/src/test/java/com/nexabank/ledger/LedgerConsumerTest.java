package com.nexabank.ledger;

import java.util.UUID;
import org.apache.kafka.clients.consumer.ConsumerRecord;
import org.junit.jupiter.api.Test;
import tools.jackson.databind.ObjectMapper;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class LedgerConsumerTest {
    private final LedgerPosting posting = mock(LedgerPosting.class);
    private final LedgerConsumer consumer = new LedgerConsumer(new ObjectMapper(), posting);
    private final String transfer = UUID.randomUUID().toString();
    private final String source = UUID.randomUUID().toString();
    private final String target = UUID.randomUUID().toString();
    private final String payload = """
            {"eventId":"%s","eventType":"TransferCompleted","eventVersion":1,"transferId":"%s",
             "sourceAccountId":"%s","targetAccountId":"%s","amount":500.00,"currency":"INR",
             "correlationId":"trace-1","occurredAt":"2026-12-29T10:52:24.496754100Z"}
            """.formatted(UUID.randomUUID(), transfer, source, target);

    private void send(String key, String value) {
        consumer.consume(new ConsumerRecord<>("nexabank.transfers.completed", 0, 0, key, value));
    }

    @Test void rejectsInvalidEventsBeforePosting() {
        assertThrows(IllegalArgumentException.class, () -> send("wrong", payload));
        for (String invalid : new String[] {
                payload.replace("TransferCompleted", "TransferFailed"),
                payload.replace("Version\":1", "Version\":2"),
                payload.replace(target, source), payload.replace("INR", "inr"),
                payload.replace("500.00", "0"), payload.replace("500.00", "-1"),
                payload.replace("500.00", "1.00001"), payload.replace("500.00", "1000000000000000")
        }) assertThrows(IllegalArgumentException.class, () -> send(transfer, invalid));
        verifyNoInteractions(posting);
    }

    @Test void propagatesPostingFailuresToKafka() {
        var failure = new IllegalStateException("SQL unavailable");
        doThrow(failure).when(posting).post(any());
        assertSame(failure, assertThrows(IllegalStateException.class, () -> send(transfer, payload)));
    }
}
